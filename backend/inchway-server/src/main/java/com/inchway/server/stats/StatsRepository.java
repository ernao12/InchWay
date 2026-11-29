package com.inchway.server.stats;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 统计看板的 SQL（FR-W06）。时间一律由调用方按注入的 Clock 算好再传进来（铁律 2）。 */
@Repository
public class StatsRepository {

    /** 已提交的上报（草稿不算）。 */
    static final String SUBMITTED = "('IN_REVIEW', 'SUBMITTED', 'MERGED', 'REJECTED')";

    /** 工单数据范围：all 为 true 时不限单位，否则只统计 orgId（为 null 时什么都匹配不到）。 */
    record OrderScope(boolean all, Long orgId) {
    }

    record EventCounts(long active, long pending, long reportsToday, long aiScreened, long aiPassed) {
    }

    record OrderCounts(long closed, long onTime, Double avgHours, long open, long overdue) {
    }

    record DayCount(LocalDate day, long n, long onTime) {
    }

    record HexRow(long i, long j, long count, double weight, double[] xs, double[] ys) {
    }

    record RecurrentRow(long eventId, String typeCode, String typeName, String status, int recurrenceCount,
                        OffsetDateTime firstSeenAt, double lng, double lat) {
    }

    record ComplianceCounts(long problems, long open, long rectified, long observed, long recurred) {
    }

    private final JdbcClient jdbc;

    public StatsRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    EventCounts eventCounts(Instant todayStart, Instant from) {
        return jdbc.sql("""
                        SELECT (SELECT count(*) FROM obstacle_event WHERE status = 'ACTIVE') AS active,
                               (SELECT count(*) FROM obstacle_event WHERE status = 'PENDING') AS pending,
                               (SELECT count(*) FROM obstacle_report
                                 WHERE status IN %1$s AND created_at >= :todayStart) AS reports_today,
                               (SELECT count(*) FROM obstacle_report
                                 WHERE status IN %1$s AND created_at >= :from AND ai_prob IS NOT NULL) AS ai_screened,
                               (SELECT count(*) FROM obstacle_report
                                 WHERE status IN %1$s AND created_at >= :from AND ai_prob IS NOT NULL
                                   AND (ai_result ->> 'obstaclePresent') = 'true') AS ai_passed
                        """.formatted(SUBMITTED))
                .param("todayStart", odt(todayStart)).param("from", odt(from))
                .query((rs, i) -> new EventCounts(rs.getLong("active"), rs.getLong("pending"),
                        rs.getLong("reports_today"), rs.getLong("ai_screened"), rs.getLong("ai_passed")))
                .single();
    }

    OrderCounts orderCounts(Instant from, Instant now, OrderScope scope) {
        return jdbc.sql("""
                        SELECT count(*) FILTER (WHERE status = 'CLOSED' AND closed_at >= :from) AS closed,
                               count(*) FILTER (WHERE status = 'CLOSED' AND closed_at >= :from
                                                  AND closed_at <= sla_deadline) AS on_time,
                               CAST(avg(EXTRACT(EPOCH FROM closed_at - created_at) / 3600.0)
                                   FILTER (WHERE status = 'CLOSED' AND closed_at >= :from) AS double precision) AS avg_hours,
                               count(*) FILTER (WHERE status NOT IN ('CLOSED', 'CANCELLED')) AS open,
                               count(*) FILTER (WHERE status NOT IN ('CLOSED', 'CANCELLED')
                                                  AND sla_deadline < :now) AS overdue
                        FROM work_order
                        WHERE (:all OR org_id = CAST(:orgId AS bigint))
                        """)
                .param("from", odt(from)).param("now", odt(now))
                .param("all", scope.all()).param("orgId", scope.orgId())
                .query((rs, i) -> new OrderCounts(rs.getLong("closed"), rs.getLong("on_time"),
                        rs.getObject("avg_hours", Double.class), rs.getLong("open"), rs.getLong("overdue")))
                .single();
    }

    /** 按北京时间的日期统计已提交的上报。 */
    List<DayCount> reportsByDay(Instant from) {
        return jdbc.sql("""
                        SELECT CAST(created_at AT TIME ZONE 'Asia/Shanghai' AS date) AS day, count(*) AS n
                        FROM obstacle_report
                        WHERE status IN %s AND created_at >= :from
                        GROUP BY 1
                        """.formatted(SUBMITTED))
                .param("from", odt(from))
                .query((rs, i) -> new DayCount(rs.getObject("day", LocalDate.class), rs.getLong("n"), 0))
                .list();
    }

    /** 按北京时间的日期统计办结的工单（n）和其中按时办结的（onTime）。 */
    List<DayCount> closedOrdersByDay(Instant from, OrderScope scope) {
        return jdbc.sql("""
                        SELECT CAST(closed_at AT TIME ZONE 'Asia/Shanghai' AS date) AS day, count(*) AS n,
                               count(*) FILTER (WHERE closed_at <= sla_deadline) AS on_time
                        FROM work_order
                        WHERE status = 'CLOSED' AND closed_at >= :from AND (:all OR org_id = CAST(:orgId AS bigint))
                        GROUP BY 1
                        """)
                .param("from", odt(from)).param("all", scope.all()).param("orgId", scope.orgId())
                .query((rs, i) -> new DayCount(rs.getObject("day", LocalDate.class), rs.getLong("n"),
                        rs.getLong("on_time")))
                .list();
    }

    List<TypeCount> typeCounts(Instant from) {
        return jdbc.sql("""
                        SELECT e.type_code, t.name, t.category, count(*) AS n
                        FROM obstacle_event e JOIN obstacle_type t ON t.code = e.type_code
                        WHERE e.first_seen_at >= :from AND e.status <> 'REJECTED'
                        GROUP BY e.type_code, t.name, t.category
                        ORDER BY n DESC, e.type_code
                        """)
                .param("from", odt(from))
                .query((rs, i) -> new TypeCount(rs.getString("type_code"), rs.getString("name"),
                        rs.getString("category"), rs.getLong("n")))
                .list();
    }

    /**
     * 蜂窝聚合（规划 §6 SQL 6 的改进版）：不先铺满整个可视范围再和事件求交，而是对每个事件只生成覆盖它的那一两个格子，
     * 取真正包含它的一个，计算量只和事件数有关。格网对齐 EPSG:3857 的原点，同一个边长下各次请求的格子编号一致。
     *
     * @param size3857 EPSG:3857 下的边长（调用方已按纬度把地面距离换算过来）
     */
    List<HexRow> hexCells(double minLng, double minLat, double maxLng, double maxLat, double size3857,
                          Instant now, double halfLifeAfterEndHours, int limit) {
        return jdbc.sql("""
                        WITH ev AS (
                            SELECT e.id,
                                   e.severity * fn_credibility(e.log_odds, e.log_odds_at, e.status, t.prior,
                                       t.half_life_hours, e.expected_end_at, :now, :hlEnd) AS w,
                                   ST_Transform(e.geom, 3857) AS g
                            FROM obstacle_event e JOIN obstacle_type t ON t.code = e.type_code
                            WHERE e.status IN ('PENDING', 'ACTIVE')
                              AND e.geom && ST_MakeEnvelope(:minLng, :minLat, :maxLng, :maxLat, 4326)
                        ), cell AS (
                            SELECT DISTINCT ON (ev.id) ev.id, ev.w, h.i, h.j, h.geom
                            FROM ev CROSS JOIN LATERAL ST_HexagonGrid(:size, ev.g) h
                            WHERE ST_Intersects(h.geom, ev.g)
                            ORDER BY ev.id, h.i, h.j
                        ), agg AS (
                            SELECT i, j, count(*) AS n, sum(w) AS weight, (array_agg(geom))[1] AS geom
                            FROM cell GROUP BY i, j
                        )
                        SELECT agg.i, agg.j, agg.n, agg.weight, v.xs, v.ys
                        FROM agg CROSS JOIN LATERAL (
                            SELECT array_agg(ST_X(dp.geom) ORDER BY dp.path[2]) AS xs,
                                   array_agg(ST_Y(dp.geom) ORDER BY dp.path[2]) AS ys
                            FROM ST_DumpPoints(ST_Transform(agg.geom, 4326)) dp) v
                        ORDER BY agg.weight DESC, agg.i, agg.j
                        LIMIT :limit
                        """)
                .param("now", odt(now)).param("hlEnd", halfLifeAfterEndHours)
                .param("minLng", minLng).param("minLat", minLat).param("maxLng", maxLng).param("maxLat", maxLat)
                .param("size", size3857).param("limit", limit)
                .query((rs, i) -> new HexRow(rs.getLong("i"), rs.getLong("j"), rs.getLong("n"),
                        rs.getDouble("weight"), doubles(rs, "xs"), doubles(rs, "ys")))
                .list();
    }

    /** 反复点位：复发次数 ≥ 2，且是复发链上最新的一个（没有后继事件）。 */
    List<RecurrentRow> recurrentPoints(int limit) {
        return jdbc.sql("""
                        SELECT e.id, e.type_code, t.name, e.status, e.recurrence_count, e.first_seen_at,
                               ST_X(e.geom) AS lng, ST_Y(e.geom) AS lat
                        FROM obstacle_event e JOIN obstacle_type t ON t.code = e.type_code
                        WHERE e.recurrence_count >= 2
                          AND NOT EXISTS (SELECT 1 FROM obstacle_event n WHERE n.previous_event_id = e.id)
                        ORDER BY e.recurrence_count DESC, e.first_seen_at DESC, e.id DESC
                        LIMIT :limit
                        """)
                .param("limit", limit)
                .query((rs, i) -> new RecurrentRow(rs.getLong("id"), rs.getString("type_code"), rs.getString("name"),
                        rs.getString("status"), rs.getInt("recurrence_count"),
                        rs.getObject("first_seen_at", OffsetDateTime.class), rs.getDouble("lng"), rs.getDouble("lat")))
                .list();
    }

    /**
     * 合规统计的一组。整改时间取“工单验收”证据的时间；复发指同一位置的后继事件（previous_event_id 指向它）
     * 在整改后 30 天内首次发现。
     *
     * @param observedBefore 整改时间不晚于这一刻的才算观察期已满（= 现在 − 30 天）
     */
    ComplianceCounts compliance(List<String> typeCodes, Instant from, Instant observedBefore) {
        return jdbc.sql("""
                        WITH ev AS (
                            SELECT e.id, e.status,
                                   (SELECT min(v.created_at) FROM obstacle_evidence v
                                     WHERE v.event_id = e.id AND v.kind = 'ORDER_RESOLVED') AS rectified_at
                            FROM obstacle_event e
                            WHERE e.type_code IN (:codes) AND e.status <> 'REJECTED' AND e.first_seen_at >= :from
                        )
                        SELECT count(*) AS problems,
                               count(*) FILTER (WHERE status IN ('PENDING', 'ACTIVE')) AS open,
                               count(rectified_at) AS rectified,
                               count(*) FILTER (WHERE rectified_at <= :observedBefore) AS observed,
                               count(*) FILTER (WHERE rectified_at <= :observedBefore AND EXISTS (
                                   SELECT 1 FROM obstacle_event n
                                   WHERE n.previous_event_id = ev.id
                                     AND n.first_seen_at <= ev.rectified_at + INTERVAL '30 days')) AS recurred
                        FROM ev
                        """)
                .param("codes", typeCodes).param("from", odt(from)).param("observedBefore", odt(observedBefore))
                .query((rs, i) -> new ComplianceCounts(rs.getLong("problems"), rs.getLong("open"),
                        rs.getLong("rectified"), rs.getLong("observed"), rs.getLong("recurred")))
                .single();
    }

    private static double[] doubles(ResultSet rs, String column) throws SQLException {
        Array a = rs.getArray(column);
        Object[] values = (Object[]) a.getArray();
        double[] out = new double[values.length];
        for (int k = 0; k < values.length; k++) {
            out[k] = ((Number) values[k]).doubleValue();
        }
        return out;
    }

    private static OffsetDateTime odt(Instant t) {
        return OffsetDateTime.ofInstant(t, ZoneOffset.UTC);
    }
}
