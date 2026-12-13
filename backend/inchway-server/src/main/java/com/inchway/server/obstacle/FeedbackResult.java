package com.inchway.server.obstacle;

import com.inchway.fusion.EventStatus;
import io.swagger.v3.oas.annotations.media.Schema;

/** “还在吗？”反馈融合后的结果（FR-U06）。Δℓ 与事件时间线（FR-W04）里这条证据的值一致。 */
@Schema(description = "“还在吗？”反馈的结果")
public record FeedbackResult(
        @Schema(description = "事件 ID") long eventId,
        @Schema(description = "true 还在、false 没了") boolean stillThere,
        @Schema(description = "这条反馈的权重：同一用户 24 小时内对同一事件的第 k 条证据乘 γ^(k−1)") double weight,
        @Schema(description = "这条反馈贡献的对数几率变化 Δℓ；信誉不高于 0.5 的用户为 0") double deltaLogOdds,
        @Schema(description = "反馈前的可信度（衰减到反馈时刻）") double credibilityBefore,
        @Schema(description = "反馈后的可信度") double credibility,
        @Schema(description = "反馈前的状态") EventStatus statusBefore,
        @Schema(description = "反馈后的状态") EventStatus status,
        @Schema(description = "反馈人离事件的距离（米）") double distanceM) {
}
