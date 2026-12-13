package com.inchway.server.stats;

import io.swagger.v3.oas.annotations.media.Schema;

/** 蜂窝聚合的一个格子（只返回有活事件的格子）。 */
@Schema(description = "蜂窝聚合的一个格子")
public record HexCell(
        @Schema(description = "格网列号（ST_HexagonGrid 的 i）") long i,
        @Schema(description = "格网行号（ST_HexagonGrid 的 j）") long j,
        @Schema(description = "格子里的活事件数（生效 + 疑似）") long count,
        @Schema(description = "风险权重：Σ 严重度 × 当前可信度") double weight,
        @Schema(description = "六边形顶点 [lng, lat]，首尾相同，按 crs 声明的坐标系") double[][] ring) {
}
