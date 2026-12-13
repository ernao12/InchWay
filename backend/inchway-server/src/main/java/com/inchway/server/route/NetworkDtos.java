package com.inchway.server.route;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 管理端的试点路网图层（规划 §7.3 地图图层“试点路网”）。坐标按请求声明的 crs。 */
public final class NetworkDtos {

    private NetworkDtos() {
    }

    @Schema(description = "试点路网：片区边界、边和特殊节点（地铁出入口、站厅）")
    public record NetworkView(
            @Schema(description = "坐标系") String crs,
            @Schema(description = "片区") List<ZoneView> zones,
            @Schema(description = "边，按编号排序") List<EdgeView> edges,
            @Schema(description = "地铁出入口和站厅节点；普通路口不返回") List<NodeView> nodes) {
    }

    @Schema(description = "试点片区")
    public record ZoneView(
            @Schema(description = "片区代码，如 CAMPUS、HUAZHUANG") String code,
            @Schema(description = "片区名称") String name,
            @Schema(description = "边界（首尾相同的闭合环），每项 [经度, 纬度]") double[][] ring) {
    }

    @Schema(description = "路网边")
    public record EdgeView(
            @Schema(description = "边编号") long id,
            @Schema(description = "所在片区") String zone,
            @Schema(description = "类型：SIDEWALK、CROSSING、CURB_RAMP、RAMP、STAIRS、ELEVATOR、ESCALATOR、FOOTWAY")
            String type,
            @Schema(description = "来源：OSM 地图数据、GAP 补缺口的连接线、STATION 车站建模、MANUAL 人工核实后补的连接",
                    nullable = true) String origin,
            @Schema(description = "长度（米）") double lengthM,
            @Schema(description = "坡度（%），沿几何方向上坡为正", nullable = true) Double slopePct,
            @Schema(description = "净宽（米）", nullable = true) Double widthM,
            @Schema(description = "路面", nullable = true) String surface,
            @Schema(description = "有没有盲道") boolean tactile,
            @Schema(description = "路缘高差（厘米）", nullable = true) Double kerbHeightCm,
            @Schema(description = "过街有没有信号灯；不清楚为 null", nullable = true) Boolean signal,
            @Schema(description = "过街有没有提示音；不清楚为 null", nullable = true) Boolean audibleSignal,
            @Schema(description = "人工封闭的原因（如“直梯暂停使用”）；没封闭为 null", nullable = true) String closureNote,
            @Schema(description = "几何，每项 [经度, 纬度]") double[][] path) {
    }

    @Schema(description = "特殊节点")
    public record NodeView(
            @Schema(description = "节点编号") long id,
            @Schema(description = "所在片区") String zone,
            @Schema(description = "类型：METRO_ENTRANCE 地铁出入口、STATION_HALL 站厅") String type,
            @Schema(description = "地铁站名（出入口才有）", nullable = true) String stationName,
            @Schema(description = "出入口编号（出入口才有）", nullable = true) String entranceCode,
            @Schema(description = "经度") double lng,
            @Schema(description = "纬度") double lat) {
    }
}
