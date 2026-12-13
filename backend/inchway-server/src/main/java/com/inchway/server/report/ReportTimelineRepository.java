package com.inchway.server.report;

import java.sql.Array;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 上报时间线（FR-U04）要读的几张表：复核任务、事件状态变化、工单流转。只读，不取任何人的身份和处理说明。 */
@Repository
public class ReportTimelineRepository {

    /** 复核任务；eventId 是任务关联（或复核后融合进）的事件。 */
    record ReviewRow(String targetType, long reportId, Long eventId, List<String> reasons, String decision,
                     OffsetDateTime createdAt, OffsetDateTime decidedAt) {
    }

    record StatusRow(String fromStatus, String toStatus, OffsetDateTime at) {
    }

    /** 工单流转；orgName 只有派单时有（派给哪个单位）。 */
    record OrderLogRow(String action, String orgName, OffsetDateTime at) {
    }

    private final JdbcClient jdbc;

    public ReportTimelineRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 和这条上报有关的复核任务：它自己触发的（上报级或事件级），以及它融合进的事件的事件级任务。
     * 别人的上报复核后合并进同一个事件，那条上报级任务不算。
     */
    List<ReviewRow> reviews(long reportId, Long eventId) {
        return jdbc.sql("""
                        SELECT target_type, report_id, event_id, reasons, decision, created_at, decided_at
                        FROM review_task
                        WHERE report_id = :reportId OR (target_type = 'EVENT' AND event_id = :eventId)
                        ORDER BY created_at, id
                        """)
                .param("reportId", reportId).param("eventId", eventId)
                .query((rs, i) -> new ReviewRow(rs.getString("target_type"), rs.getLong("report_id"),
                        rs.getObject("event_id", Long.class), strings(rs.getArray("reasons")),
                        rs.getString("decision"), rs.getObject("created_at", OffsetDateTime.class),
                        rs.getObject("decided_at", OffsetDateTime.class)))
                .list();
    }

    List<StatusRow> statusChanges(long eventId) {
        return jdbc.sql("""
                        SELECT from_status, to_status, created_at FROM obstacle_event_status_log
                        WHERE event_id = :eventId ORDER BY created_at, id
                        """)
                .param("eventId", eventId)
                .query((rs, i) -> new StatusRow(rs.getString("from_status"), rs.getString("to_status"),
                        rs.getObject("created_at", OffsetDateTime.class)))
                .list();
    }

    List<OrderLogRow> orderLogs(long eventId) {
        return jdbc.sql("""
                        SELECT l.action, o.name AS org_name, l.created_at
                        FROM work_order w
                        JOIN work_order_log l ON l.order_id = w.id
                        LEFT JOIN sys_org o ON o.id = l.org_id AND l.action = 'DISPATCH'
                        WHERE w.event_id = :eventId
                        ORDER BY l.created_at, l.id
                        """)
                .param("eventId", eventId)
                .query((rs, i) -> new OrderLogRow(rs.getString("action"), rs.getString("org_name"),
                        rs.getObject("created_at", OffsetDateTime.class)))
                .list();
    }

    Optional<String> eventStatus(long eventId) {
        return jdbc.sql("SELECT status FROM obstacle_event WHERE id = :id").param("id", eventId)
                .query(String.class).optional();
    }

    Optional<String> typeName(String code) {
        return jdbc.sql("SELECT name FROM obstacle_type WHERE code = :code").param("code", code)
                .query(String.class).optional();
    }

    private static List<String> strings(Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
