package com.inchway.server.review;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;
import java.util.List;

/** 复核队列里的一条任务（规划 §7.3 工作台左栏）。 */
@Schema(description = "复核队列里的一条任务")
public record ReviewTaskSummary(
        @Schema(description = "任务 ID") long id,
        @Schema(description = "REPORT：还没融合的上报（AI 识别失败）；EVENT：已融合的事件") String targetType,
        @Schema(description = "进入队列的原因") List<ReviewReason> reasons,
        @Schema(description = "优先级 = 严重度 × 不确定性 × 等待时长，越大越靠前") double priority,
        @Schema(description = "已等待的分钟数") long waitingMinutes,
        @Schema(description = "触发复核的上报") long reportId,
        @Schema(description = "类型编码：EVENT 类为事件的类型，REPORT 类为上报者选的类型", example = "A01") String typeCode,
        @Schema(description = "类型名称") String typeName,
        @Schema(description = "严重等级 1–5") int severity,
        @Schema(description = "事件 ID，REPORT 类为 null", nullable = true) Long eventId,
        @Schema(description = "事件状态，REPORT 类为 null", nullable = true) String eventStatus,
        @Schema(description = "事件当前可信度，REPORT 类为 null", nullable = true) Double credibility,
        @Schema(description = "进入队列的时间") OffsetDateTime createdAt) {
}
