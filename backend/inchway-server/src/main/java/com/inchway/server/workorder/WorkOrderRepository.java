package com.inchway.server.workorder;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** work_order、work_order_log 的读写。“超时”不存库，按 sla_deadline 与传入的当前时刻现算（演示时钟加速时同步变化）。 */
@Repository
public class WorkOrderRepository {

    private static final String SELECT = """
            SELECT w.id, w.event_id, w.org_id, o.name AS org_name, w.status, w.severity, w.sla_deadline,
                   w.dispatched_at, w.closed_at, w.created_at, w.version, e.type_code, t.name AS type_name,
                   e.status AS event_status, ST_X(e.geom) AS lng, ST_Y(e.geom) AS lat, e.recurrence_count,
                   (w.status NOT IN ('CLOSED', 'CANCELLED') AND w.sla_deadline < :now) AS overdue
            FROM work_order w
            JOIN obstacle_event e ON e.id = w.event_id
            JOIN obstacle_type t ON t.code = e.type_code
            LEFT JOIN sys_org o ON o.id = w.org_id
            """;

    private static final String FILTER = """
             WHERE (CAST(:status AS varchar) IS NULL OR w.status = CAST(:status AS varchar))
               AND (CAST(:orgId AS bigint) IS NULL OR w.org_id = CAST(:orgId AS bigint))
               AND (:overdueOnly = FALSE OR (w.status NOT IN ('CLOSED', 'CANCELLED') AND w.sla_deadline < :now))
            """;

    private final JdbcClient jdbc;

    public WorkOrderRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 一张工单及其事件信息（坐标 WGS-84）。 */
    public record OrderRow(long id, long eventId, Long orgId, String orgName, WorkOrderStatus status, int severity,
                           OffsetDateTime slaDeadline, OffsetDateTime dispatchedAt, OffsetDateTime closedAt,
                           OffsetDateTime createdAt, int version, String typeCode, String typeName,
                           String eventStatus, double lng, double lat, int recurrenceCount, boolean overdue) {
    }

    /** 一条流转记录。 */
    public record LogRow(long id, WorkOrderAction action, WorkOrderStatus fromStatus, WorkOrderStatus toStatus,
                         String operatorName, String orgName, String comment, String photoKey,
                         OffsetDateTime createdAt) {
    }

    /** 同一位置的历史事件（派单时附上，反复点位醒目标出，FR-W05）。 */
    public record HistoryRow(long eventId, String typeCode, String typeName, String status,
                             OffsetDateTime firstSeenAt, int recurrenceCount, double distanceM) {
    }

    /** 建单；这个事件已经有没结束的工单时什么也不做，返回 empty。 */
    public Optional<Long> insert(long eventId, int severity, Instant slaDeadline, Instant now) {
        return jdbc.sql("""
                        INSERT INTO work_order (event_id, status, severity, sla_deadline, created_at)
                        VALUES (:eventId, 'TO_DISPATCH', :severity, :deadline, :now)
                        ON CONFLICT (event_id) WHERE status NOT IN ('CLOSED', 'CANCELLED') DO NOTHING
                        RETURNING id
                        """)
                .param("eventId", eventId).param("severity", severity).param("deadline", odt(slaDeadline))
                .param("now", odt(now))
                .query(Long.class).optional();
    }

    public Optional<OrderRow> find(long id, Instant now) {
        return jdbc.sql(SELECT + " WHERE w.id = :id").param("id", id).param("now", odt(now))
                .query(WorkOrderRepository::map).optional();
    }

    public Optional<OrderRow> findOpenByEvent(long eventId, Instant now) {
        return jdbc.sql(SELECT + " WHERE w.event_id = :eventId AND w.status NOT IN ('CLOSED', 'CANCELLED')")
                .param("eventId", eventId).param("now", odt(now))
                .query(WorkOrderRepository::map).optional();
    }

    /** 列表：超时的排前面，其余按时限由近到远。 */
    public List<OrderRow> page(WorkOrderStatus status, Long orgId, boolean overdueOnly, Instant now, int limit,
                               long offset) {
        return jdbc.sql(SELECT + FILTER + " ORDER BY overdue DESC, w.status IN ('CLOSED', 'CANCELLED'), "
                        + "w.sla_deadline, w.id LIMIT :limit OFFSET :offset")
                .param("status", status == null ? null : status.name()).param("orgId", orgId)
                .param("overdueOnly", overdueOnly).param("now", odt(now)).param("limit", limit)
                .param("offset", offset)
                .query(WorkOrderRepository::map).list();
    }

    public long count(WorkOrderStatus status, Long orgId, boolean overdueOnly, Instant now) {
        return jdbc.sql("SELECT count(*) FROM work_order w" + FILTER)
                .param("status", status == null ? null : status.name()).param("orgId", orgId)
                .param("overdueOnly", overdueOnly).param("now", odt(now))
                .query(Long.class).single();
    }

    /** 乐观锁更新状态；返回 false 表示刚被别人改过。 */
    public boolean transition(long id, int version, WorkOrderStatus to, Long orgId, OffsetDateTime dispatchedAt,
                              Instant closedAt) {
        return jdbc.sql("""
                        UPDATE work_order SET status = :to, org_id = :orgId, dispatched_at = :dispatchedAt,
                            closed_at = :closedAt, version = version + 1
                        WHERE id = :id AND version = :version
                        """)
                .param("to", to.name()).param("orgId", orgId).param("dispatchedAt", dispatchedAt)
                .param("closedAt", closedAt == null ? null : odt(closedAt)).param("id", id)
                .param("version", version)
                .update() == 1;
    }

    public void log(long orderId, WorkOrderAction action, WorkOrderStatus from, WorkOrderStatus to, Long operatorId,
                    Long orgId, String comment, String photoKey, Instant now) {
        jdbc.sql("""
                        INSERT INTO work_order_log (order_id, action, from_status, to_status, operator_id, org_id,
                            comment, photo_key, created_at)
                        VALUES (:orderId, :action, :from, :to, :operatorId, :orgId, :comment, :photoKey, :now)
                        """)
                .param("orderId", orderId).param("action", action.name())
                .param("from", from == null ? null : from.name()).param("to", to.name())
                .param("operatorId", operatorId).param("orgId", orgId).param("comment", comment)
                .param("photoKey", photoKey).param("now", odt(now))
                .update();
    }

    public List<LogRow> logs(long orderId) {
        return jdbc.sql("""
                        SELECT l.id, l.action, l.from_status, l.to_status, u.display_name, o.name AS org_name,
                               l.comment, l.photo_key, l.created_at
                        FROM work_order_log l
                        LEFT JOIN sys_user u ON u.id = l.operator_id
                        LEFT JOIN sys_org o ON o.id = l.org_id
                        WHERE l.order_id = :orderId
                        ORDER BY l.created_at, l.id
                        """)
                .param("orderId", orderId)
                .query((rs, i) -> new LogRow(rs.getLong("id"), WorkOrderAction.valueOf(rs.getString("action")),
                        status(rs.getString("from_status")), status(rs.getString("to_status")),
                        rs.getString("display_name"), rs.getString("org_name"), rs.getString("comment"),
                        rs.getString("photo_key"), rs.getObject("created_at", OffsetDateTime.class)))
                .list();
    }

    /** 责任区包含这个点的处置单位；有多个时取面积最小（最具体）的。 */
    public Optional<Long> orgForPoint(double lng, double lat) {
        return jdbc.sql("""
                        SELECT id FROM sys_org
                        WHERE service_area IS NOT NULL
                          AND ST_Contains(service_area, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326))
                        ORDER BY ST_Area(service_area::geography)
                        LIMIT 1
                        """)
                .param("lng", lng).param("lat", lat)
                .query(Long.class).optional();
    }

    public boolean orgExists(long orgId) {
        return jdbc.sql("SELECT count(*) FROM sys_org WHERE id = :id").param("id", orgId)
                .query(Long.class).single() > 0;
    }

    /** 事件位置附近、指定时刻以来的其他事件（含已结束的）。 */
    public List<HistoryRow> history(long eventId, double lng, double lat, double radiusM, Instant since, int limit) {
        return jdbc.sql("""
                        SELECT e.id, e.type_code, t.name, e.status, e.first_seen_at, e.recurrence_count,
                               ST_Distance(e.geom::geography, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography) AS d
                        FROM obstacle_event e JOIN obstacle_type t ON t.code = e.type_code
                        WHERE e.id <> :eventId AND e.first_seen_at >= :since
                          AND ST_DWithin(e.geom::geography, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography, :radius)
                        ORDER BY e.first_seen_at DESC
                        LIMIT :limit
                        """)
                .param("eventId", eventId).param("lng", lng).param("lat", lat).param("since", odt(since))
                .param("radius", radiusM).param("limit", limit)
                .query((rs, i) -> new HistoryRow(rs.getLong("id"), rs.getString("type_code"), rs.getString("name"),
                        rs.getString("status"), rs.getObject("first_seen_at", OffsetDateTime.class),
                        rs.getInt("recurrence_count"), rs.getDouble("d")))
                .list();
    }

    /** 事件的全部上报人（验收通过时回写信誉）。 */
    public List<Long> reporters(long eventId) {
        return jdbc.sql("""
                        SELECT DISTINCT user_id FROM obstacle_evidence
                        WHERE event_id = :eventId AND kind = 'REPORT' AND user_id IS NOT NULL
                        """)
                .param("eventId", eventId).query(Long.class).list();
    }

    public Optional<Double> typeSlaHours(String typeCode) {
        return jdbc.sql("SELECT sla_hours FROM obstacle_type WHERE code = :code").param("code", typeCode)
                .query((rs, i) -> rs.getObject("sla_hours", Double.class)).optional().filter(v -> v != null);
    }

    private static OrderRow map(ResultSet rs, int rowNum) throws SQLException {
        return new OrderRow(rs.getLong("id"), rs.getLong("event_id"), rs.getObject("org_id", Long.class),
                rs.getString("org_name"), status(rs.getString("status")), rs.getInt("severity"),
                rs.getObject("sla_deadline", OffsetDateTime.class), rs.getObject("dispatched_at", OffsetDateTime.class),
                rs.getObject("closed_at", OffsetDateTime.class), rs.getObject("created_at", OffsetDateTime.class),
                rs.getInt("version"), rs.getString("type_code"), rs.getString("type_name"),
                rs.getString("event_status"), rs.getDouble("lng"), rs.getDouble("lat"),
                rs.getInt("recurrence_count"), rs.getBoolean("overdue"));
    }

    private static WorkOrderStatus status(String s) {
        return s == null ? null : WorkOrderStatus.valueOf(s);
    }

    private static OffsetDateTime odt(Instant i) {
        return OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
