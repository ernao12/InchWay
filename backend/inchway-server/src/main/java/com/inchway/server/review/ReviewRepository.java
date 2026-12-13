package com.inchway.server.review;

import com.inchway.common.geo.LngLat;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** review_task、audit_log 的读写，以及复核工作台用到的查询（候选事件、相似图片、上报者历史）。坐标为 WGS-84。 */
@Repository
public class ReviewRepository {

    /**
     * 任务及其展示信息：EVENT 类取事件的类型、严重度和现算可信度；REPORT 类取上报者选的类型和严重度。
     * 参数 :now、:hlEnd 用于 fn_credibility。
     */
    private static final String SELECT = """
            SELECT t.id, t.target_type, t.report_id, t.event_id, t.reasons, t.status, t.decision, t.created_at,
                   COALESCE(e.type_code, r.user_type_code, 'E99') AS type_code,
                   COALESCE(et.name, rt.name, '未选择类型') AS type_name,
                   COALESCE(e.severity, r.user_severity, rt.default_severity, 3) AS severity,
                   e.status AS event_status,
                   CASE WHEN e.id IS NULL THEN NULL
                        ELSE fn_credibility(e.log_odds, e.log_odds_at, e.status, et.prior, et.half_life_hours,
                                            e.expected_end_at, :now, :hlEnd) END AS credibility
            FROM review_task t
            JOIN obstacle_report r ON r.id = t.report_id
            LEFT JOIN obstacle_type rt ON rt.code = r.user_type_code
            LEFT JOIN obstacle_event e ON e.id = t.event_id
            LEFT JOIN obstacle_type et ON et.code = e.type_code
            """;

    private final JdbcClient jdbc;

    public ReviewRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 一条任务。 */
    public record TaskRow(long id, String targetType, long reportId, Long eventId, List<ReviewReason> reasons,
                          String status, ReviewDecision decision, OffsetDateTime createdAt, String typeCode,
                          String typeName, int severity, String eventStatus, Double credibility) {
    }

    /** 附近的活事件。 */
    public record CandidateRow(long id, String typeCode, String typeName, String status, double credibility,
                               double distanceM, double lng, double lat) {
    }

    /** 相似图片。 */
    public record SimilarRow(long reportId, boolean sameUser, int hammingDistance, OffsetDateTime createdAt) {
    }

    /** 上报者被复核证实、驳回的次数。 */
    public record ReporterHistory(long approved, long rejected) {
    }

    /** AI 识别失败的上报进队列（一条上报只提交一次，不会重复）。 */
    public void insertReportTask(long reportId, List<ReviewReason> reasons, Instant now) {
        jdbc.sql("""
                        INSERT INTO review_task (target_type, report_id, reasons, created_at)
                        VALUES ('REPORT', :reportId, CAST(:reasons AS text[]), :now)
                        """)
                .param("reportId", reportId).param("reasons", toArrayLiteral(reasons)).param("now", odt(now))
                .update();
    }

    /** 已融合的事件进队列；这个事件已经有待复核任务时，把新原因并进去（同一事件同时只有一个待复核任务）。 */
    public void upsertEventTask(long reportId, long eventId, List<ReviewReason> reasons, Instant now) {
        jdbc.sql("""
                        INSERT INTO review_task (target_type, report_id, event_id, reasons, created_at)
                        VALUES ('EVENT', :reportId, :eventId, CAST(:reasons AS text[]), :now)
                        ON CONFLICT (event_id) WHERE status = 'OPEN' AND event_id IS NOT NULL
                        DO UPDATE SET reasons = ARRAY(
                            SELECT DISTINCT unnest(review_task.reasons || EXCLUDED.reasons) ORDER BY 1)
                        """)
                .param("reportId", reportId).param("eventId", eventId)
                .param("reasons", toArrayLiteral(reasons)).param("now", odt(now))
                .update();
    }

    /** 待复核的任务（按进队时间取前 limit 条，排序由调用方按优先级做）。 */
    public List<TaskRow> findOpen(Instant now, double halfLifeAfterEndHours, int limit) {
        return jdbc.sql(SELECT + " WHERE t.status = 'OPEN' ORDER BY t.created_at, t.id LIMIT :limit")
                .param("now", odt(now)).param("hlEnd", halfLifeAfterEndHours).param("limit", limit)
                .query(ReviewRepository::mapTask).list();
    }

    public Optional<TaskRow> find(long id, Instant now, double halfLifeAfterEndHours) {
        return jdbc.sql(SELECT + " WHERE t.id = :id")
                .param("id", id).param("now", odt(now)).param("hlEnd", halfLifeAfterEndHours)
                .query(ReviewRepository::mapTask).optional();
    }

    /** 处理结论前锁住任务行，两个审核员同时提交时后到的会看到任务已处理。 */
    public Optional<TaskRow> findForUpdate(long id, Instant now, double halfLifeAfterEndHours) {
        return jdbc.sql(SELECT + " WHERE t.id = :id FOR UPDATE OF t")
                .param("id", id).param("now", odt(now)).param("hlEnd", halfLifeAfterEndHours)
                .query(ReviewRepository::mapTask).optional();
    }

    public boolean close(long id, ReviewDecision decision, String decidedType, Integer decidedSeverity, Long eventId,
                         long decidedBy, Instant now, String note) {
        return jdbc.sql("""
                        UPDATE review_task SET status = 'DONE', decision = :decision, decided_type = :type,
                            decided_severity = :severity, event_id = COALESCE(CAST(:eventId AS bigint), event_id),
                            decided_by = :by, decided_at = :now, note = :note
                        WHERE id = :id AND status = 'OPEN'
                        """)
                .param("decision", decision.name()).param("type", decidedType).param("severity", decidedSeverity)
                .param("eventId", eventId).param("by", decidedBy).param("now", odt(now)).param("note", note)
                .param("id", id)
                .update() == 1;
    }

    /** 上报位置附近的活事件（不含正在复核的事件），按距离由近到远。 */
    public List<CandidateRow> candidates(LngLat p, Long excludeEventId, double radiusM, Instant now,
                                         double halfLifeAfterEndHours, int limit) {
        return jdbc.sql("""
                        SELECT e.id, e.type_code, t.name, e.status,
                               fn_credibility(e.log_odds, e.log_odds_at, e.status, t.prior, t.half_life_hours,
                                              e.expected_end_at, :now, :hlEnd) AS credibility,
                               ST_Distance(e.geom::geography, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography) AS d,
                               ST_X(e.geom) AS ex, ST_Y(e.geom) AS ey
                        FROM obstacle_event e JOIN obstacle_type t ON t.code = e.type_code
                        WHERE e.status IN ('PENDING', 'ACTIVE') AND e.id <> COALESCE(CAST(:exclude AS bigint), -1)
                          AND ST_DWithin(e.geom::geography, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography, :radius)
                        ORDER BY d
                        LIMIT :limit
                        """)
                .param("now", odt(now)).param("hlEnd", halfLifeAfterEndHours)
                .param("lng", p.lng()).param("lat", p.lat()).param("exclude", excludeEventId)
                .param("radius", radiusM).param("limit", limit)
                .query((rs, i) -> new CandidateRow(rs.getLong("id"), rs.getString("type_code"), rs.getString("name"),
                        rs.getString("status"), rs.getDouble("credibility"), rs.getDouble("d"), rs.getDouble("ex"),
                        rs.getDouble("ey")))
                .list();
    }

    /** pHash 汉明距离不超过 maxDistance 的其他上报的照片（§6.2.1：≤ 8 视为相似）。目前全表比对，数据量小时足够。 */
    public List<SimilarRow> similarPhotos(long reportId, long phash, long userId, int maxDistance, int limit) {
        return jdbc.sql("""
                        SELECT m.report_id, r.user_id = :userId AS same_user,
                               bit_count((m.phash # :hash)::bit(64)) AS dist, r.created_at
                        FROM report_media m JOIN obstacle_report r ON r.id = m.report_id
                        WHERE m.phash IS NOT NULL AND m.report_id <> :reportId
                          AND bit_count((m.phash # :hash)::bit(64)) <= :maxDistance
                        ORDER BY dist, r.created_at DESC
                        LIMIT :limit
                        """)
                .param("userId", userId).param("hash", phash).param("reportId", reportId)
                .param("maxDistance", maxDistance).param("limit", limit)
                .query((rs, i) -> new SimilarRow(rs.getLong("report_id"), rs.getBoolean("same_user"),
                        rs.getInt("dist"), rs.getObject("created_at", OffsetDateTime.class)))
                .list();
    }

    public ReporterHistory reporterHistory(long userId) {
        return jdbc.sql("""
                        SELECT count(*) FILTER (WHERE t.decision IN ('APPROVE', 'MERGE')) AS approved,
                               count(*) FILTER (WHERE t.decision = 'REJECT') AS rejected
                        FROM review_task t JOIN obstacle_report r ON r.id = t.report_id
                        WHERE r.user_id = :userId AND t.status = 'DONE'
                        """)
                .param("userId", userId)
                .query((rs, i) -> new ReporterHistory(rs.getLong("approved"), rs.getLong("rejected")))
                .single();
    }

    public void audit(long operatorId, String action, String targetType, long targetId, String ip, Instant now) {
        jdbc.sql("""
                        INSERT INTO audit_log (operator_id, action, target_type, target_id, ip, created_at)
                        VALUES (:operatorId, :action, :targetType, :targetId, :ip, :now)
                        """)
                .param("operatorId", operatorId).param("action", action).param("targetType", targetType)
                .param("targetId", targetId).param("ip", ip).param("now", odt(now))
                .update();
    }

    private static TaskRow mapTask(ResultSet rs, int rowNum) throws SQLException {
        String decision = rs.getString("decision");
        return new TaskRow(rs.getLong("id"), rs.getString("target_type"), rs.getLong("report_id"),
                rs.getObject("event_id", Long.class), reasons(rs.getArray("reasons")), rs.getString("status"),
                decision == null ? null : ReviewDecision.valueOf(decision),
                rs.getObject("created_at", OffsetDateTime.class), rs.getString("type_code"),
                rs.getString("type_name"), rs.getInt("severity"), rs.getString("event_status"),
                rs.getObject("credibility", Double.class));
    }

    private static List<ReviewReason> reasons(Array array) throws SQLException {
        List<ReviewReason> list = new ArrayList<>();
        if (array != null) {
            for (Object o : (Object[]) array.getArray()) {
                list.add(ReviewReason.valueOf(o.toString()));
            }
        }
        return list;
    }

    /** 枚举名只含大写字母和下划线，直接拼成 PostgreSQL 数组字面量 {A,B}。 */
    private static String toArrayLiteral(List<ReviewReason> reasons) {
        return reasons.stream().map(Enum::name).collect(Collectors.joining(",", "{", "}"));
    }

    private static OffsetDateTime odt(Instant i) {
        return OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
