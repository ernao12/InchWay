package com.inchway.server.review;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** 提交复核结论（规划 §7.3：A 通过、R 驳回、M 合并、T 改类型、1–5 改严重度）。 */
@Schema(description = "复核结论")
public record DecisionRequest(
        @Schema(description = "APPROVE 通过、REJECT 驳回、MERGE 合并") @NotNull(message = "请选择复核结论")
        ReviewDecision decision,
        @Schema(description = "确认（或改成）的类型；不填保持原类型。驳回时忽略", example = "A01") String typeCode,
        @Schema(description = "确认（或改成）的严重等级 1–5；不填保持原值。驳回时忽略") @Min(1) @Max(5) Integer severity,
        @Schema(description = "合并进的事件 ID，decision 为 MERGE 时必填") Long mergeIntoEventId) {
}
