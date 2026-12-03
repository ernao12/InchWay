package com.inchway.server.route;

import com.inchway.common.api.ApiResponse;
import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.geo.CoordTransformer;
import com.inchway.common.geo.Crs;
import com.inchway.common.geo.LngLat;
import com.inchway.server.route.NetworkDtos.EdgeView;
import com.inchway.server.route.NetworkDtos.NetworkView;
import com.inchway.server.route.NetworkDtos.NodeView;
import com.inchway.server.route.NetworkDtos.ZoneView;
import com.inchway.server.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端：试点路网图层（规划 §7.3）。只返回试点路网（zone 不为空的行），测试里手工造的路网不返回。
 * 试点规模几百条边，一次全给，不分页。/api/v1/admin/** 只允许管理端角色。
 */
@RestController
@RequestMapping("/api/v1/admin/network")
@Tag(name = "试点路网", description = "管理端的路网图层：片区、边、地铁出入口")
public class AdminNetworkController {

    private final JdbcClient jdbc;

    public AdminNetworkController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping
    @Operation(summary = "试点路网",
            description = "片区边界、全部边（含来源和人工封闭原因）、地铁出入口和站厅；zone 不传时返回全部片区")
    public ApiResponse<NetworkView> network(
            @Parameter(description = "片区代码，如 CAMPUS、HUAZHUANG；不传返回全部") @RequestParam(required = false) String zone,
            @Parameter(description = "坐标系：GCJ02（默认）或 WGS84") @RequestParam(required = false) String crs) {
        Crs c = Crs.parse(crs);
        String z = zone == null || zone.isBlank() ? null : zone.trim();
        List<ZoneView> zones = jdbc.sql("""
                        SELECT z.code, z.name, v.xs, v.ys
                        FROM pilot_zone z
                        CROSS JOIN LATERAL (
                            SELECT array_agg(ST_X(dp.geom) ORDER BY dp.path[1]) AS xs,
                                   array_agg(ST_Y(dp.geom) ORDER BY dp.path[1]) AS ys
                            FROM ST_DumpPoints(ST_ExteriorRing(z.geom)) dp) v
                        WHERE CAST(:zone AS varchar) IS NULL OR z.code = :zone
                        ORDER BY z.code
                        """)
                .param("zone", z)
                .query((rs, i) -> new ZoneView(rs.getString("code"), rs.getString("name"), path(rs, c)))
                .list();
        if (z != null && zones.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "没有这个试点片区：" + z);
        }
        List<EdgeView> edges = jdbc.sql("""
                        SELECT e.id, e.zone, e.edge_type, e.origin, e.length_m, e.slope_pct, e.width_m, e.surface,
                               e.tactile, e.kerb_height_cm, e.signal, e.audible_signal,
                               (SELECT string_agg(DISTINCT ep.note, '；') FROM edge_penalty ep
                                WHERE ep.edge_id = e.id AND ep.blocked AND ep.note IS NOT NULL) AS closure,
                               v.xs, v.ys
                        FROM ped_edge e
                        CROSS JOIN LATERAL (
                            SELECT array_agg(ST_X(dp.geom) ORDER BY dp.path[1]) AS xs,
                                   array_agg(ST_Y(dp.geom) ORDER BY dp.path[1]) AS ys
                            FROM ST_DumpPoints(e.geom) dp) v
                        WHERE e.zone IS NOT NULL AND (CAST(:zone AS varchar) IS NULL OR e.zone = :zone)
                        ORDER BY e.id
                        """)
                .param("zone", z)
                .query((rs, i) -> new EdgeView(rs.getLong("id"), rs.getString("zone"), rs.getString("edge_type"),
                        rs.getString("origin"), rs.getDouble("length_m"), rs.getObject("slope_pct", Double.class),
                        rs.getObject("width_m", Double.class), rs.getString("surface"), rs.getBoolean("tactile"),
                        rs.getObject("kerb_height_cm", Double.class), rs.getObject("signal", Boolean.class),
                        rs.getObject("audible_signal", Boolean.class), rs.getString("closure"), path(rs, c)))
                .list();
        List<NodeView> nodes = jdbc.sql("""
                        SELECT n.id, n.zone, n.node_type, me.station_name, me.entrance_code,
                               ST_X(n.geom) AS lng, ST_Y(n.geom) AS lat
                        FROM ped_node n
                        LEFT JOIN metro_entrance me ON me.node_id = n.id
                        WHERE n.zone IS NOT NULL AND n.node_type <> 'JUNCTION'
                          AND (CAST(:zone AS varchar) IS NULL OR n.zone = :zone)
                        ORDER BY n.id
                        """)
                .param("zone", z)
                .query((rs, i) -> {
                    LngLat p = CoordTransformer.fromWgs84(new LngLat(rs.getDouble("lng"), rs.getDouble("lat")), c);
                    return new NodeView(rs.getLong("id"), rs.getString("zone"), rs.getString("node_type"),
                            rs.getString("station_name"), rs.getString("entrance_code"), p.lng(), p.lat());
                })
                .list();
        return ApiResponse.ok(new NetworkView(c.name(), zones, edges, nodes), TraceIdFilter.current());
    }

    /** xs、ys 两列（WGS-84）换成请求的坐标系，组成 [[经度, 纬度], …]。 */
    private static double[][] path(ResultSet rs, Crs crs) throws SQLException {
        double[] xs = doubles(rs.getArray("xs"));
        double[] ys = doubles(rs.getArray("ys"));
        double[][] out = new double[xs.length][];
        for (int k = 0; k < xs.length; k++) {
            LngLat p = CoordTransformer.fromWgs84(new LngLat(xs[k], ys[k]), crs);
            out[k] = new double[] {p.lng(), p.lat()};
        }
        return out;
    }

    private static double[] doubles(Array array) throws SQLException {
        if (array == null) {
            return new double[0];
        }
        Object[] values = (Object[]) array.getArray();
        double[] out = new double[values.length];
        for (int k = 0; k < values.length; k++) {
            out[k] = ((Number) values[k]).doubleValue();
        }
        return out;
    }
}
