package com.inchway.server.report;

import com.inchway.server.obstacle.FusionOutcome;
import io.swagger.v3.oas.annotations.media.Schema;

/** 提交结果：上报融合进了哪个事件、事件现在的状态和可信度。 */
@Schema(description = "提交结果")
public record SubmitResult(
        @Schema(description = "上报 ID") long reportId,
        @Schema(description = "融合结果") FusionOutcome fusion) {
}
