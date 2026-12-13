package com.inchway.server.stats;

import cn.dev33.satoken.stp.StpUtil;
import com.inchway.common.api.ApiResponse;
import com.inchway.common.geo.Crs;
import com.inchway.server.user.UserEntity;
import com.inchway.server.user.UserService;
import com.inchway.server.web.BboxParam;
import com.inchway.server.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 统计看板（FR-W06，规划 §4.6 {@code /admin/stats/**}）。 */
@RestController
@RequestMapping("/api/v1/admin/stats")
@Tag(name = "统计", description = "KPI、趋势、类型分布、蜂窝聚合、反复点位、合规统计")
public class StatsController {

    private final StatsService stats;
    private final UserService users;

    public StatsController(StatsService stats, UserService users) {
        this.stats = stats;
        this.users = users;
    }

    @GetMapping("/kpi")
    @Operation(summary = "KPI 行",
            description = "活跃障碍数、今日上报、AI 初筛通过率、平均处置时长、整改及时率、超时未办；"
                    + "工单类指标处置单位账号只统计本单位")
    public ApiResponse<KpiView> kpi(
            @Parameter(description = "统计窗口（天）") @RequestParam(defaultValue = "30") int days,
            @Parameter(description = "只统计这个处置单位的工单（处置单位账号忽略此项）")
            @RequestParam(required = false) Long orgId) {
        return ApiResponse.ok(stats.kpi(days, orgId, viewer()), TraceIdFilter.current());
    }

    @GetMapping("/trend")
    @Operation(summary = "每日趋势", description = "最近 days 天（含今天，北京时间）每天的上报数、办结工单数和按时办结数")
    public ApiResponse<List<TrendDay>> trend(
            @Parameter(description = "天数") @RequestParam(defaultValue = "30") int days,
            @Parameter(description = "只统计这个处置单位的工单（处置单位账号忽略此项）")
            @RequestParam(required = false) Long orgId) {
        return ApiResponse.ok(stats.trend(days, orgId, viewer()), TraceIdFilter.current());
    }

    @GetMapping("/types")
    @Operation(summary = "障碍类型分布", description = "窗口内首次发现的事件（不含被驳回的），按数量降序")
    public ApiResponse<List<TypeCount>> types(
            @Parameter(description = "统计窗口（天）") @RequestParam(defaultValue = "30") int days) {
        return ApiResponse.ok(stats.types(days), TraceIdFilter.current());
    }

    @GetMapping("/hex")
    @Operation(summary = "蜂窝聚合",
            description = "可视范围内活事件（生效 + 疑似）按六边形格子聚合，权重 = Σ 严重度 × 当前可信度；只返回有事件的格子")
    public ApiResponse<HexView> hex(
            @Parameter(description = "可视范围：minLng,minLat,maxLng,maxLat", example = "116.39,39.90,116.42,39.93")
            @RequestParam String bbox,
            @Parameter(description = "六边形边长（米，25–5000）") @RequestParam(defaultValue = "200") double sizeM,
            @Parameter(description = "坐标系：GCJ02（默认）或 WGS84") @RequestParam(required = false) String crs) {
        Crs c = Crs.parse(crs);
        return ApiResponse.ok(stats.hex(BboxParam.parse(bbox).toWgs84(c), sizeM, c), TraceIdFilter.current());
    }

    @GetMapping("/recurrent")
    @Operation(summary = "反复点位榜", description = "复发次数 ≥ 2 的位置（同一位置出现 3 次及以上），按复发次数降序")
    public ApiResponse<List<RecurrentPoint>> recurrent(
            @Parameter(description = "条数（1–100）") @RequestParam(defaultValue = "10") int limit,
            @Parameter(description = "坐标系：GCJ02（默认）或 WGS84") @RequestParam(required = false) String crs) {
        return ApiResponse.ok(stats.recurrent(limit, Crs.parse(crs)), TraceIdFilter.current());
    }

    @GetMapping("/compliance")
    @Operation(summary = "合规统计",
            description = "盲道连续性（A03、A05）、坡道（B01–B04）、电梯（D01）的问题数、整改率和整改后 30 天复发率")
    public ApiResponse<List<ComplianceRow>> compliance(
            @Parameter(description = "统计窗口（天）") @RequestParam(defaultValue = "90") int days) {
        return ApiResponse.ok(stats.compliance(days), TraceIdFilter.current());
    }

    private StatsService.Viewer viewer() {
        UserEntity u = users.get(StpUtil.getLoginIdAsLong());
        return new StatsService.Viewer(u.getRole(), u.getOrgId());
    }
}
