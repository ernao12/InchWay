package com.inchway.server.stats;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 蜂窝聚合图层（规划 §6 SQL 6、§7.3 地图图层）。 */
@Schema(description = "蜂窝聚合图层")
public record HexView(
        @Schema(description = "六边形边长（米，地面距离）") double sizeM,
        @Schema(description = "格子里的最大风险权重（色阶上限）；没有格子时为 0") double maxWeight,
        @Schema(description = "有活事件的格子，按权重降序") List<HexCell> cells) {
}
