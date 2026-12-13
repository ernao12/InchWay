package com.inchway.server.route;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/** 画像路由的请求与响应（FR-U07、FR-S06）。坐标按请求的 crs 声明的坐标系。 */
public final class RouteDtos {

    private RouteDtos() {
    }

    @Schema(description = "一个点")
    public record PointParam(
            @Schema(description = "经度", example = "116.397") double lng,
            @Schema(description = "纬度", example = "39.909") double lat) {
    }

    @Schema(description = "路线规划请求：终点给一个点，或者给地铁站名（按画像推荐出入口）")
    public record PlanRequest(
            @Schema(description = "起点") @NotNull @Valid PointParam from,
            @Schema(description = "终点；和 stationName 二选一", nullable = true) @Valid PointParam to,
            @Schema(description = "终点地铁站名；和 to 二选一", nullable = true) String stationName,
            @Schema(description = "出行画像") @NotNull Profile profile,
            @Schema(description = "坐标系：GCJ02（默认）或 WGS84", nullable = true) String crs,
            @Schema(description = "是否同时给出普通最短路做对比（默认是）", nullable = true) Boolean compare) {
    }

    @Schema(description = "路线规划结果")
    public record RoutePlan(
            @Schema(description = "出行画像") Profile profile,
            @Schema(description = "坐标系") String crs,
            @Schema(description = "按画像规划的路线；走不通时为 null", nullable = true) RouteView route,
            @Schema(description = "走不通的原因", nullable = true) String unreachableReason,
            @Schema(description = "普通最短路（不考虑画像和障碍，只按长度；扶梯仍只能顺行）", nullable = true)
            RouteView shortest,
            @Schema(description = "最短路上会遇到、画像路线避开了的障碍；画像路线走不通时为空（最短路上的障碍见 shortest.events）")
            List<RouteEvent> avoidedEvents,
            @Schema(description = "终点是地铁站时的出入口推荐", nullable = true) StationChoice station) {
    }

    @Schema(description = "一条路线")
    public record RouteView(
            @Schema(description = "长度（米）") double lengthM,
            @Schema(description = "画像代价（等效米）：长度加候梯、等灯的等效长度，乘属性和障碍倍率") double costM,
            @Schema(description = "折线顶点 [lng, lat]，按行进方向") double[][] path,
            @Schema(description = "逐段说明，按行进方向") List<RouteSegment> segments,
            @Schema(description = "沿途对当前画像有影响的活事件（沿途提示）") List<RouteEvent> events) {
    }

    @Schema(description = "路线上的一段（一条边）")
    public record RouteSegment(
            @Schema(description = "边编号") long edgeId,
            @Schema(description = "边类型：SIDEWALK、CROSSING、CURB_RAMP、RAMP、STAIRS、ELEVATOR、ESCALATOR、FOOTWAY")
            String edgeType,
            @Schema(description = "长度（米）") double lengthM,
            @Schema(description = "沿行进方向的坡度（%），上坡为正", nullable = true) Double slopePct,
            @Schema(description = "过街是否有信号灯", nullable = true) Boolean signal) {
    }

    @Schema(description = "路线相关的活事件")
    public record RouteEvent(
            @Schema(description = "事件编号") long eventId,
            @Schema(description = "类型编码") String typeCode,
            @Schema(description = "类型名称") String typeName,
            @Schema(description = "PENDING 疑似 / ACTIVE 生效") String status,
            @Schema(description = "严重度") int severity,
            @Schema(description = "当前可信度") double credibility,
            @Schema(description = "对当前画像是否构成阻断（生效且画像倍率为“阻断”）") boolean blocking,
            @Schema(description = "经度（按 crs）") double lng,
            @Schema(description = "纬度（按 crs）") double lat) {
    }

    @Schema(description = "地铁站出入口推荐（§6.3）")
    public record StationChoice(
            @Schema(description = "站名") String stationName,
            @Schema(description = "推荐的出入口编号；都走不通时为 null", nullable = true) String chosenCode,
            @Schema(description = "推荐理由，如“推荐 D 口：B 口电梯停用；D 口有直梯”") String reason,
            @Schema(description = "各出入口对当前画像的情况，按代价从低到高，走不通的排最后") List<EntranceOption> entrances) {
    }

    @Schema(description = "一个出入口对当前画像的情况")
    public record EntranceOption(
            @Schema(description = "出入口编号", example = "D") String code,
            @Schema(description = "有无无障碍直梯") boolean hasElevator,
            @Schema(description = "扶梯方向（以进站为准）：UP、DOWN、BOTH、NONE") String escalator,
            @Schema(description = "有无坡道") boolean hasRamp,
            @Schema(description = "当前画像能否从这个口进站") boolean reachable,
            @Schema(description = "经这个口进站的画像代价（等效米）", nullable = true) Double costM,
            @Schema(description = "说明，如“电梯停用（事件 #12）”“只有楼梯”") List<String> notes) {
    }

    @Schema(description = "地铁站及其出入口（供选择终点）")
    public record StationView(
            @Schema(description = "站名") String stationName,
            @Schema(description = "出入口编号") List<String> entranceCodes,
            @Schema(description = "第一个出入口的经度（按 crs），用于在地图上标注") double lng,
            @Schema(description = "第一个出入口的纬度（按 crs）") double lat) {
    }

    @Schema(description = "试点片区：路线只在片区内规划（v1.28）")
    public record PilotZoneView(
            @Schema(description = "片区代码，如 CAMPUS、HUAZHUANG") String code,
            @Schema(description = "片区名称") String name,
            @Schema(description = "中心经度（按 crs）") double lng,
            @Schema(description = "中心纬度（按 crs）") double lat,
            @Schema(description = "外包框西边经度") double west,
            @Schema(description = "外包框南边纬度") double south,
            @Schema(description = "外包框东边经度") double east,
            @Schema(description = "外包框北边纬度") double north) {
    }
}
