package com.inchway.server.report;

import com.inchway.server.obstacle.FusionOutcome;
import com.inchway.server.review.ReviewReason;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 提交结果：上报融合进了哪个事件、事件现在的状态和可信度；或者进了人工复核队列。 */
@Schema(description = "提交结果")
public record SubmitResult(
        @Schema(description = "上报 ID") long reportId,
        @Schema(description = "上报的新状态：SUBMITTED 新建事件、MERGED 合并进已有事件、IN_REVIEW 等待人工复核（AI 识别失败）")
        String reportStatus,
        @Schema(description = "融合结果；等待人工复核时为 null", nullable = true) FusionOutcome fusion,
        @Schema(description = "进入人工复核队列的原因；不需要复核时为空列表") List<ReviewReason> reviewReasons) {
}
