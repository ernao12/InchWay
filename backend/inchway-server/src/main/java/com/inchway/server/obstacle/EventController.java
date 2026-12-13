package com.inchway.server.obstacle;

import cn.dev33.satoken.stp.StpUtil;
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
import jakarta.validation.Valid;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 障碍事件（FR-U05 附近障碍、FR-U06 “还在吗？”；鸿蒙端预警也用附近查询拉取事件）。 */
@RestController
@RequestMapping("/api/v1/events")
@Tag(name = "障碍事件", description = "融合后的障碍事件")
public class EventController {

    private static final double MAX_RADIUS_M = 2000;

    private final JdbcClient jdbc;
    private final Clock clock;
    private final FusionParams params;
    private final PublicEventService publicEvents;

    public EventController(JdbcClient jdbc, Clock clock, FusionParams params, PublicEventService publicEvents) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.params = params;
        this.publicEvents = publicEvents;
    }

    @GetMapping("/nearby")
    @Operation(summary = "附近的活事件（生效和待确认）",
            description = "可信度用数据库函数 fn_credibility 按当前时刻现算，与融合引擎一致；按距离由近到远，最多 200 条")
    public ApiResponse<List<NearbyEventView>> nearby(
            @Parameter(description = "经度") @RequestParam double lng,
            @Parameter(description = "纬度") @RequestParam double lat,
            @Parameter(description = "半径（米），默认 500，最大 2000") @RequestParam(defaultValue = "500") double radius,
            @Parameter(description = "坐标系：GCJ02（默认）或 WGS84") @RequestParam(required = false) String crs) {
        if (!(radius > 0 && radius <= MAX_RADIUS_M)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "radius 要大于 0 米、不超过 2000 米");
        }
        Crs c = Crs.parse(crs);
        LngLat q = CoordTransformer.toWgs84(new LngLat(lng, lat), c);
        double halfLifeAfterEndHours = params.halfLifeAfterEnd().toSeconds() / 3600.0;
        List<NearbyEventView> list = jdbc.sql("""
                        SELECT e.id, e.type_code, t.name, t.category, e.severity, e.status,
                               fn_credibility(e.log_odds, e.log_odds_at, e.status, t.prior, t.half_life_hours,
                                              e.expected_end_at, :now, :hlEnd) AS credibility,
                               ST_X(e.geom) AS lng, ST_Y(e.geom) AS lat,
                               ST_Distance(e.geom::geography, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography) AS d,
                               e.reporter_count, e.recurrence_count, e.last_evidence_at
                        FROM obstacle_event e JOIN obstacle_type t ON t.code = e.type_code
                        WHERE e.status IN ('PENDING', 'ACTIVE')
                          AND ST_DWithin(e.geom::geography, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography, :radius)
                        ORDER BY d
                        LIMIT 200
                        """)
                .param("now", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .param("hlEnd", halfLifeAfterEndHours)
                .param("lng", q.lng()).param("lat", q.lat()).param("radius", radius)
                .query((rs, i) -> {
                    LngLat p = CoordTransformer.fromWgs84(new LngLat(rs.getDouble("lng"), rs.getDouble("lat")), c);
                    return new NearbyEventView(rs.getLong("id"), rs.getString("type_code"), rs.getString("name"),
                            rs.getString("category"), rs.getInt("severity"), rs.getString("status"),
                            rs.getDouble("credibility"), p.lng(), p.lat(), c.name(), rs.getDouble("d"),
                            rs.getInt("reporter_count"), rs.getInt("recurrence_count"),
                            rs.getObject("last_evidence_at", OffsetDateTime.class));
                })
                .list();
        return ApiResponse.ok(list, TraceIdFilter.current());
    }

    @GetMapping("/{id}")
    @Operation(summary = "事件详情（公众端）",
            description = "已结束的事件也能查（状态为 EXPIRED、REJECTED、RESOLVED），用于从旧链接点进来时说明情况；"
                    + "带上当前用户最近一次反馈和下一次可以反馈的时间")
    public ApiResponse<EventDetailView> publicDetail(
            @PathVariable long id,
            @Parameter(description = "坐标系：GCJ02（默认）或 WGS84") @RequestParam(required = false) String crs) {
        return ApiResponse.ok(publicEvents.detail(id, StpUtil.getLoginIdAsLong(), Crs.parse(crs)),
                TraceIdFilter.current());
    }

    @PostMapping("/{id}/feedback")
    @Operation(summary = "“还在吗？”反馈：确认还在或否认",
            description = "作为融合证据：确认 Δℓ = w_c·max(0, logit r_u)，否认 Δℓ = −w_d·max(0, logit r_u)；"
                    + "同一用户 24 小时内的重复证据按 γ^(k−1) 折扣。要在事件 200 米以内（位置只用来核对，不存库）；"
                    + "同一用户对同一事件 10 分钟内只能反馈一次（409）；事件已结束返回 409")
    public ApiResponse<FeedbackResult> feedback(@PathVariable long id, @Valid @RequestBody FeedbackRequest request) {
        return ApiResponse.ok(publicEvents.feedback(id, StpUtil.getLoginIdAsLong(), request), TraceIdFilter.current());
    }
}
