package com.inchway.server.obstacle;

import com.inchway.common.api.ApiResponse;
import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.geo.CoordTransformer;
import com.inchway.common.geo.Crs;
import com.inchway.common.geo.LngLat;
import com.inchway.fusion.FusionParams;
import com.inchway.server.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 管理端：障碍事件地图（FR-W02）。/api/v1/admin/** 只允许管理端角色。 */
@RestController
@RequestMapping("/api/v1/admin/events")
@Tag(name = "管理端事件", description = "Web 管理端的事件地图与查询")
public class AdminEventController {

    private static final int MAX_ROWS = 1000;

    private final JdbcClient jdbc;
    private final Clock clock;
    private final FusionParams params;
    private final EventTimelineService timelines;

    public AdminEventController(JdbcClient jdbc, Clock clock, FusionParams params, EventTimelineService timelines) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.params = params;
        this.timelines = timelines;
    }

    @GetMapping
    @Operation(summary = "地图可视范围内的活事件",
            description = "bbox 为 西,南,东,北（按 crs 声明的坐标系）；可信度按当前时刻现算；最多 1000 条，按最近证据时间倒序")
    public ApiResponse<List<MapEventView>> inViewport(
            @Parameter(description = "可视范围：minLng,minLat,maxLng,maxLat", example = "116.39,39.90,116.42,39.93")
            @RequestParam String bbox,
            @Parameter(description = "坐标系：GCJ02（默认）或 WGS84") @RequestParam(required = false) String crs) {
        Crs c = Crs.parse(crs);
        double[] b = parseBbox(bbox);
        LngLat sw = CoordTransformer.toWgs84(new LngLat(b[0], b[1]), c);
        LngLat ne = CoordTransformer.toWgs84(new LngLat(b[2], b[3]), c);
        List<MapEventView> rows = jdbc.sql("""
                        SELECT e.id, e.type_code, t.name, t.category, e.severity, e.status,
                               fn_credibility(e.log_odds, e.log_odds_at, e.status, t.prior, t.half_life_hours,
                                              e.expected_end_at, :now, :hlEnd) AS credibility,
                               ST_X(e.geom) AS lng, ST_Y(e.geom) AS lat, e.reporter_count, e.recurrence_count,
                               e.first_seen_at, e.last_evidence_at
                        FROM obstacle_event e JOIN obstacle_type t ON t.code = e.type_code
                        WHERE e.status IN ('PENDING', 'ACTIVE')
                          AND e.geom && ST_MakeEnvelope(:minLng, :minLat, :maxLng, :maxLat, 4326)
                        ORDER BY e.last_evidence_at DESC
                        LIMIT :limit
                        """)
                .param("now", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .param("hlEnd", params.halfLifeAfterEnd().toSeconds() / 3600.0)
                .param("minLng", Math.min(sw.lng(), ne.lng())).param("minLat", Math.min(sw.lat(), ne.lat()))
                .param("maxLng", Math.max(sw.lng(), ne.lng())).param("maxLat", Math.max(sw.lat(), ne.lat()))
                .param("limit", MAX_ROWS)
                .query((rs, i) -> {
                    LngLat p = CoordTransformer.fromWgs84(new LngLat(rs.getDouble("lng"), rs.getDouble("lat")), c);
                    return new MapEventView(rs.getLong("id"), rs.getString("type_code"), rs.getString("name"),
                            rs.getString("category"), rs.getInt("severity"), rs.getString("status"),
                            rs.getDouble("credibility"), p.lng(), p.lat(), rs.getInt("reporter_count"),
                            rs.getInt("recurrence_count"), rs.getObject("first_seen_at", OffsetDateTime.class),
                            rs.getObject("last_evidence_at", OffsetDateTime.class));
                })
                .list();
        return ApiResponse.ok(rows, TraceIdFilter.current());
    }

    @GetMapping("/extent")
    @Operation(summary = "全部活事件的外包框",
            description = "地图首次打开和点“查看全部”时用来定位（试点范围定下来之前没有固定的默认中心）；没有活事件时 data 为 null")
    public ApiResponse<EventExtentView> extent(
            @Parameter(description = "坐标系：GCJ02（默认）或 WGS84") @RequestParam(required = false) String crs) {
        Crs c = Crs.parse(crs);
        // 不带 GROUP BY 的聚合总是恰好返回一行；没有活事件时 n = 0、外包框为 NULL
        ExtentRow r = jdbc.sql("""
                        SELECT ST_XMin(x.ext) AS min_lng, ST_YMin(x.ext) AS min_lat,
                               ST_XMax(x.ext) AS max_lng, ST_YMax(x.ext) AS max_lat, x.n
                        FROM (SELECT ST_Extent(geom) AS ext, count(*) AS n
                              FROM obstacle_event WHERE status IN ('PENDING', 'ACTIVE')) x
                        """)
                .query((rs, i) -> new ExtentRow(rs.getLong("n"), rs.getDouble("min_lng"), rs.getDouble("min_lat"),
                        rs.getDouble("max_lng"), rs.getDouble("max_lat")))
                .single();
        if (r.n() == 0) {
            return ApiResponse.ok(null, TraceIdFilter.current());
        }
        LngLat sw = CoordTransformer.fromWgs84(new LngLat(r.minLng(), r.minLat()), c);
        LngLat ne = CoordTransformer.fromWgs84(new LngLat(r.maxLng(), r.maxLat()), c);
        EventExtentView v = new EventExtentView(Math.min(sw.lng(), ne.lng()), Math.min(sw.lat(), ne.lat()),
                Math.max(sw.lng(), ne.lng()), Math.max(sw.lat(), ne.lat()), r.n());
        return ApiResponse.ok(v, TraceIdFilter.current());
    }

    @GetMapping("/{id}/timeline")
    @Operation(summary = "事件可信度时间线",
            description = "P(t) 曲线（服务端按融合引擎的衰减公式采样）、迟滞阈值和每条证据的贡献（FR-W04）")
    public ApiResponse<EventTimelineView> timeline(
            @PathVariable long id,
            @Parameter(description = "坐标系：GCJ02（默认）或 WGS84") @RequestParam(required = false) String crs) {
        return ApiResponse.ok(timelines.timeline(id, Crs.parse(crs)), TraceIdFilter.current());
    }

    private record ExtentRow(long n, double minLng, double minLat, double maxLng, double maxLat) {
    }

    private static double[] parseBbox(String bbox) {
        String[] parts = bbox.split(",");
        if (parts.length != 4) {
            throw new BizException(ErrorCode.PARAM_INVALID, "bbox 格式为 minLng,minLat,maxLng,maxLat");
        }
        double[] v = new double[4];
        try {
            for (int i = 0; i < 4; i++) {
                v[i] = Double.parseDouble(parts[i].trim());
            }
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "bbox 里有不是数字的值", e);
        }
        if (Math.abs(v[2] - v[0]) > 1 || Math.abs(v[3] - v[1]) > 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "可视范围太大（经纬度跨度都不能超过 1 度），请放大地图");
        }
        return v;
    }
}
