package com.inchway.server.obstacle;

import com.inchway.fusion.EventStatus;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 一条上报融合后的结果。
 *
 * @param eventId         关联到或新建的事件
 * @param merged          true 表示合并进已有事件，false 表示新建
 * @param eventStatus     融合后的事件状态
 * @param credibility     融合后的可信度
 * @param recurrenceCount 该位置的复发次数（≥ 2 即“反复点位”）
 */
@Schema(description = "上报融合结果")
public record FusionOutcome(long eventId, boolean merged, EventStatus eventStatus, double credibility,
                            int recurrenceCount) {
}
