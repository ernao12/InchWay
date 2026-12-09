package com.inchway.server.route;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 画像路由的 SQL（规划 §5.6、§6 SQL 4–5）。代价函数在 V8 迁移里；事件惩罚在这里按请求时刻的可信度现算：
 * 每条边的倍率 = ∏ [1 + (m − 1) × P]，生效且画像倍率为“阻断”的事件让这条边对该画像不可通行。
 */
@Repository
public class RouteRepository {

    /** 疑似的阻断类事件只做软惩罚（规划 §5.6），倍率取这个值。 */
    static final double SOFT_BLOCK_FACTOR = 10;
    /** “按坡度规则”类事件（B02 坡道坡度超标）没有实测坡度时，按 1:12–1:8 一档的上坡倍率算。 */
    static final double SLOPE_RULE_FACTOR = 3;

    /** 吸附到的节点；zone 是试点片区代码（测试里手工造的路网为 null），zoneName 是片区名称。 */
    record NodeHit(long nodeId, double distanceM, String zone, String zoneName) {
    }

    /** 片区代码和名称。 */
    record ZoneRow(String code, String name) {
    }

    /** 人工封闭（edge_penalty.blocked）且写了原因的边。 */
    record ClosureRow(long edgeId, String edgeType, String note) {
    }

    record PathRow(long edgeId, String edgeType, double lengthM, double cost, Double slopePct, Boolean signal,
                   double[] xs, double[] ys) {
    }

    record EntranceRow(String code, long nodeId, boolean hasElevator, String escalator, boolean hasRamp,
                       double lng, double lat) {
    }

    record EndCost(long node, double cost) {
    }

    record StationRow(String stationName, String code, double lng, double lat) {
    }

    /** 试点片区的中心和外包框（WGS-84）。 */
    record ZoneBox(String code, String name, double lng, double lat, double west, double south, double east,
                   double north) {
    }

    record VerticalRow(String code, long edgeId, String edgeType, double cost) {
    }

    record EventRow(long eventId, long edgeId, String typeCode, String typeName, String status, int severity,
                    double credibility, String effect, double lng, double lat) {
    }

    private final JdbcClient jdbc;

    public RouteRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 画像路由的边 SQL（交给 pgr_dijkstra）。拼进去的只有枚举名、ISO 时间和数字，不含用户输入。
     *
     * @param hlEndHours 有期限事件到期后的半衰期（小时），fn_credibility 的参数
     */
    static String profileEdges(Profile profile, Instant now, double hlEndHours) {
        String pen = EVENT_PENALTY.formatted(profile.name(), now.toString(), hlEndHours, SOFT_BLOCK_FACTOR,
                SLOPE_RULE_FACTOR);
        return PROFILE_EDGES.formatted(profile.name(), pen);
    }

    /**
     * 同一画像、不考虑障碍的边 SQL（人工封闭照算）：和 {@link #profileEdges} 只差障碍惩罚，
     * 用来判断一次规划是不是因为障碍改了道（FR-U04 帮助绕行）。
     */
    static String profileEdgesIgnoringEvents(Profile profile) {
        return PROFILE_EDGES.formatted(profile.name(), NO_EVENT_PENALTY);
    }

    /** 活事件对边的惩罚（WITH 里的 pen）：生效的阻断类不可通行，其余按可信度加权的倍率连乘。 */
    private static final String EVENT_PENALTY = """
            pen AS (
                SELECT o.edge_id,
                       bool_or(o.status = 'ACTIVE' AND t.profile_effect ->> '%1$s' = 'BLOCK') AS blocked,
                       exp(sum(ln(1 + (x.m - 1) * x.p))) AS factor
                FROM obstacle_event o
                JOIN obstacle_type t ON t.code = o.type_code
                CROSS JOIN LATERAL (
                    SELECT CASE t.profile_effect ->> '%1$s'
                               WHEN 'BLOCK' THEN %4$s
                               WHEN 'SLOPE_RULE' THEN %5$s
                               ELSE coalesce(CAST(t.profile_effect ->> '%1$s' AS double precision), 1) END AS m,
                           fn_credibility(o.log_odds, o.log_odds_at, o.status, t.prior, t.half_life_hours,
                                          o.expected_end_at, TIMESTAMPTZ '%2$s', %3$s) AS p) x
                WHERE o.status IN ('PENDING', 'ACTIVE') AND o.edge_id IS NOT NULL AND t.affects_routing
                GROUP BY o.edge_id
            )""";

    /** 不考虑障碍：pen 是空表。 */
    private static final String NO_EVENT_PENALTY = "pen AS (SELECT CAST(NULL AS bigint) AS edge_id, FALSE AS blocked, "
            + "CAST(1 AS double precision) AS factor WHERE FALSE)";

    private static final String PROFILE_EDGES = """
            WITH %2$s
            SELECT e.id, e.source, e.target,
                   CASE WHEN f.fwd < 0 OR coalesce(pen.blocked, FALSE) OR coalesce(ep.blocked, FALSE) THEN -1
                        ELSE (e.length_m + fn_edge_extra_m(e.edge_type, e.signal)) * f.fwd
                             * coalesce(pen.factor, 1) * coalesce(ep.factor, 1) END AS cost,
                   CASE WHEN f.rev < 0 OR coalesce(pen.blocked, FALSE) OR coalesce(ep.blocked, FALSE) THEN -1
                        ELSE (e.length_m + fn_edge_extra_m(e.edge_type, e.signal)) * f.rev
                             * coalesce(pen.factor, 1) * coalesce(ep.factor, 1) END AS reverse_cost
            FROM ped_edge e
            CROSS JOIN LATERAL (SELECT fn_edge_factor(e, '%1$s', 1) AS fwd,
                                       fn_edge_factor(e, '%1$s', -1) AS rev) f
            LEFT JOIN pen ON pen.edge_id = e.id
            LEFT JOIN edge_penalty ep ON ep.edge_id = e.id AND ep.profile = '%1$s'
            """;

    /** 普通最短路的边 SQL：只按长度，不看画像和障碍；扶梯仍只能顺着运行方向走。 */
    static final String SHORTEST_EDGES = """
            SELECT id, source, target, length_m AS cost,
                   CASE WHEN edge_type = 'ESCALATOR' THEN -1 ELSE length_m END AS reverse_cost
            FROM ped_edge
            """;

    /** 最近的地面节点（不吸附到站厅节点，也不吸附到没有边的孤立节点）。 */
    Optional<NodeHit> nearestNode(double lng, double lat) {
        return jdbc.sql("""
                        SELECT n.id, n.zone, z.name AS zone_name,
                               ST_Distance(n.geom::geography,
                                           ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography) AS d
                        FROM ped_node n
                        LEFT JOIN pilot_zone z ON z.code = n.zone
                        WHERE n.node_type <> 'STATION_HALL'
                          AND EXISTS (SELECT 1 FROM ped_edge e WHERE e.source = n.id OR e.target = n.id)
                        ORDER BY n.geom <-> ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)
                        LIMIT 1
                        """)
                .param("lng", lng).param("lat", lat)
                .query((rs, i) -> new NodeHit(rs.getLong("id"), rs.getDouble("d"), rs.getString("zone"),
                        rs.getString("zone_name")))
                .optional();
    }

    /** 地铁站所在的试点片区；测试里手工造的车站没有片区。 */
    Optional<ZoneRow> stationZone(String stationName) {
        return jdbc.sql("""
                        SELECT n.zone, z.name
                        FROM metro_entrance me
                        JOIN ped_node n ON n.id = me.node_id
                        JOIN pilot_zone z ON z.code = n.zone
                        WHERE me.station_name = :station
                        LIMIT 1
                        """)
                .param("station", stationName)
                .query((rs, i) -> new ZoneRow(rs.getString("zone"), rs.getString("name")))
                .optional();
    }

    /** 这些边里对该画像人工封闭、并写了原因的（如停用的直梯）。 */
    List<ClosureRow> closures(List<Long> edgeIds, Profile profile) {
        if (edgeIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT ep.edge_id, e.edge_type, ep.note
                        FROM edge_penalty ep JOIN ped_edge e ON e.id = ep.edge_id
                        WHERE ep.edge_id IN (:ids) AND ep.profile = :profile AND ep.blocked AND ep.note IS NOT NULL
                        ORDER BY ep.edge_id
                        """)
                .param("ids", edgeIds).param("profile", profile.name())
                .query((rs, i) -> new ClosureRow(rs.getLong("edge_id"), rs.getString("edge_type"), rs.getString("note")))
                .list();
    }

    /** 一对一最短路径，按行进方向返回每条边（几何已按行进方向排好）。走不通时为空列表。 */
    List<PathRow> path(String edgesSql, long start, long end) {
        return jdbc.sql("""
                        SELECT r.seq, e.id, e.edge_type, e.length_m, r.cost, e.signal,
                               CASE WHEN r.node = e.source THEN e.slope_pct ELSE -e.slope_pct END AS slope,
                               v.xs, v.ys
                        FROM pgr_dijkstra(:edges, CAST(:start AS bigint), CAST(:end AS bigint), TRUE) r
                        JOIN ped_edge e ON e.id = r.edge
                        CROSS JOIN LATERAL (
                            SELECT array_agg(ST_X(dp.geom) ORDER BY dp.path[1]) AS xs,
                                   array_agg(ST_Y(dp.geom) ORDER BY dp.path[1]) AS ys
                            FROM ST_DumpPoints(CASE WHEN r.node = e.source THEN e.geom
                                                    ELSE ST_Reverse(e.geom) END) dp) v
                        ORDER BY r.seq
                        """)
                .param("edges", edgesSql).param("start", start).param("end", end)
                .query((rs, i) -> new PathRow(rs.getLong("id"), rs.getString("edge_type"), rs.getDouble("length_m"),
                        rs.getDouble("cost"), rs.getObject("slope", Double.class), rs.getObject("signal", Boolean.class),
                        doubles(rs, "xs"), doubles(rs, "ys")))
                .list();
    }

    /** 一对多的总代价；走不通的终点不出现在结果里。 */
    List<EndCost> reachableEnds(String edgesSql, long start, List<Long> ends) {
        return jdbc.sql("""
                        SELECT end_vid, agg_cost
                        FROM pgr_dijkstraCost(:edges, CAST(:start AS bigint), CAST(ARRAY[:ends] AS bigint[]), TRUE)
                        ORDER BY agg_cost
                        """)
                .param("edges", edgesSql).param("start", start).param("ends", ends)
                .query((rs, i) -> new EndCost(rs.getLong("end_vid"), rs.getDouble("agg_cost")))
                .list();
    }

    List<EntranceRow> entrances(String stationName) {
        return jdbc.sql("""
                        SELECT me.entrance_code, me.node_id, me.has_elevator, me.escalator, me.has_ramp,
                               ST_X(n.geom) AS lng, ST_Y(n.geom) AS lat
                        FROM metro_entrance me JOIN ped_node n ON n.id = me.node_id
                        WHERE me.station_name = :station
                        ORDER BY me.entrance_code
                        """)
                .param("station", stationName)
                .query((rs, i) -> new EntranceRow(rs.getString("entrance_code"), rs.getLong("node_id"),
                        rs.getBoolean("has_elevator"), rs.getString("escalator"), rs.getBoolean("has_ramp"),
                        rs.getDouble("lng"), rs.getDouble("lat")))
                .list();
    }

    /** 试点片区，按代码排序。 */
    List<ZoneBox> zones() {
        return jdbc.sql("""
                        SELECT code, name, ST_X(ST_Centroid(geom)) AS lng, ST_Y(ST_Centroid(geom)) AS lat,
                               ST_XMin(geom) AS w, ST_YMin(geom) AS s, ST_XMax(geom) AS e, ST_YMax(geom) AS n
                        FROM pilot_zone
                        ORDER BY code
                        """)
                .query((rs, i) -> new ZoneBox(rs.getString("code"), rs.getString("name"), rs.getDouble("lng"),
                        rs.getDouble("lat"), rs.getDouble("w"), rs.getDouble("s"), rs.getDouble("e"), rs.getDouble("n")))
                .list();
    }

    /** 全部地铁站的出入口，按站名、出入口编号排序。 */
    List<StationRow> allEntrances() {
        return jdbc.sql("""
                        SELECT me.station_name, me.entrance_code, ST_X(n.geom) AS lng, ST_Y(n.geom) AS lat
                        FROM metro_entrance me JOIN ped_node n ON n.id = me.node_id
                        ORDER BY me.station_name, me.entrance_code
                        """)
                .query((rs, i) -> new StationRow(rs.getString("station_name"), rs.getString("entrance_code"),
                        rs.getDouble("lng"), rs.getDouble("lat")))
                .list();
    }

    /** 站厅节点：和这个站的出入口节点直接相连、类型为 STATION_HALL 的节点。 */
    List<Long> hallNodes(String stationName) {
        return jdbc.sql("""
                        SELECT DISTINCT h.id
                        FROM metro_entrance me
                        JOIN ped_edge e ON me.node_id IN (e.source, e.target)
                        JOIN ped_node h ON h.id = CASE WHEN e.source = me.node_id THEN e.target ELSE e.source END
                        WHERE me.station_name = :station AND h.node_type = 'STATION_HALL'
                        ORDER BY h.id
                        """)
                .param("station", stationName)
                .query(Long.class).list();
    }

    /** 出入口到站厅的竖向连接（电梯、楼梯、扶梯等）对当前画像的代价，进站方向；−1 表示走不通。 */
    List<VerticalRow> verticalLinks(String edgesSql, String stationName) {
        return jdbc.sql("""
                        SELECT me.entrance_code, c.id, e.edge_type,
                               CASE WHEN c.source = me.node_id THEN c.cost ELSE c.reverse_cost END AS cost
                        FROM metro_entrance me
                        JOIN (%s) c ON me.node_id IN (c.source, c.target)
                        JOIN ped_edge e ON e.id = c.id
                        JOIN ped_node h ON h.id = CASE WHEN c.source = me.node_id THEN c.target ELSE c.source END
                        WHERE me.station_name = :station AND h.node_type = 'STATION_HALL'
                        ORDER BY me.entrance_code, c.id
                        """.formatted(edgesSql))
                .param("station", stationName)
                .query((rs, i) -> new VerticalRow(rs.getString("entrance_code"), rs.getLong("id"),
                        rs.getString("edge_type"), rs.getDouble("cost")))
                .list();
    }

    /** 这些边上的活事件（只取会影响路由的类型），effect 是该画像在分类表里的倍率原文。 */
    List<EventRow> liveEventsOnEdges(List<Long> edgeIds, Profile profile, Instant now, double hlEndHours) {
        if (edgeIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT o.id, o.edge_id, o.type_code, t.name, o.status, o.severity,
                               fn_credibility(o.log_odds, o.log_odds_at, o.status, t.prior, t.half_life_hours,
                                              o.expected_end_at, :now, :hlEnd) AS credibility,
                               t.profile_effect ->> :profile AS effect, ST_X(o.geom) AS lng, ST_Y(o.geom) AS lat
                        FROM obstacle_event o JOIN obstacle_type t ON t.code = o.type_code
                        WHERE o.edge_id IN (:edges) AND o.status IN ('PENDING', 'ACTIVE') AND t.affects_routing
                        ORDER BY o.id
                        """)
                .param("edges", edgeIds).param("profile", profile.name())
                .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                .param("hlEnd", hlEndHours)
                .query((rs, i) -> new EventRow(rs.getLong("id"), rs.getLong("edge_id"), rs.getString("type_code"),
                        rs.getString("name"), rs.getString("status"), rs.getInt("severity"),
                        rs.getDouble("credibility"), rs.getString("effect"), rs.getDouble("lng"), rs.getDouble("lat")))
                .list();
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
}
