package com.inchway.server.obstacle;

import io.swagger.v3.oas.annotations.media.Schema;

/** 全部活事件（生效和待确认）的外包框，管理端地图用来定位。坐标按请求声明的坐标系返回。 */
@Schema(description = "活事件的外包框")
public record EventExtentView(
        @Schema(description = "西边界经度") double minLng,
        @Schema(description = "南边界纬度") double minLat,
        @Schema(description = "东边界经度") double maxLng,
        @Schema(description = "北边界纬度") double maxLat,
        @Schema(description = "活事件数") long count) {
}
