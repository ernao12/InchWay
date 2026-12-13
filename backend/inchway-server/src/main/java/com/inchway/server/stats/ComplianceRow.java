package com.inchway.server.stats;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * 合规统计的一行（FR-W06，口径对齐检察建议关注的问题）。统计对象：窗口内首次发现的事件，不含被驳回的。
 * 复发率只算整改已满 30 天的事件（观察期不满的不进分母，否则会把复发率算低）。
 */
@Schema(description = "合规统计的一行")
public record ComplianceRow(
        @Schema(description = "统计组：TACTILE 盲道连续性、RAMP 坡道、ELEVATOR 电梯") String group,
        @Schema(description = "统计组名称") String label,
        @Schema(description = "包含的类型编码") List<String> typeCodes,
        @Schema(description = "问题数") long problems,
        @Schema(description = "其中仍在生效或疑似的") long open,
        @Schema(description = "其中经工单验收整改的") long rectified,
        @Schema(description = "整改率 = rectified / problems", nullable = true) Double rectificationRate,
        @Schema(description = "整改已满 30 天的（复发率的分母）") long observed,
        @Schema(description = "其中整改后 30 天内同一位置复发的") long recurred,
        @Schema(description = "整改后 30 天复发率 = recurred / observed", nullable = true) Double recurrenceRate) {
}
