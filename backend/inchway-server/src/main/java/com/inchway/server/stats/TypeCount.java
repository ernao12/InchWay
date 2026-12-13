package com.inchway.server.stats;

import io.swagger.v3.oas.annotations.media.Schema;

/** 障碍类型分布的一行：窗口内首次发现的事件（不含被驳回的），按数量降序。 */
@Schema(description = "障碍类型分布的一行")
public record TypeCount(
        @Schema(description = "类型编码", example = "A01") String typeCode,
        @Schema(description = "类型名称") String typeName,
        @Schema(description = "大类 A–E") String category,
        @Schema(description = "事件数") long count) {
}
