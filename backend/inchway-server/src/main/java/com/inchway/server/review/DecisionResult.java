package com.inchway.server.review;

import io.swagger.v3.oas.annotations.media.Schema;

/** 复核处理结果。 */
@Schema(description = "复核处理结果")
public record DecisionResult(
        @Schema(description = "任务 ID") long taskId,
        @Schema(description = "复核结论") ReviewDecision decision,
        @Schema(description = "上报的新状态") String reportStatus,
        @Schema(description = "相关事件 ID；驳回还没融合的上报时为 null", nullable = true) Long eventId,
        @Schema(description = "事件的新状态", nullable = true) String eventStatus,
        @Schema(description = "事件的新可信度", nullable = true) Double credibility,
        @Schema(description = "上报者更新后的信誉") double reporterReliability,
        @Schema(description = "补充说明，例如“事件已经结束，只记录了审核结论”", nullable = true) String note) {
}
