package com.inchway.server.workorder;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;

/** 工单列表里的一行（FR-W05）。 */
@Schema(description = "工单")
public record WorkOrderSummary(
        @Schema(description = "工单 ID") long id,
        @Schema(description = "事件 ID") long eventId,
        @Schema(description = "状态") WorkOrderStatus status,
        @Schema(description = "建单时的严重等级（决定时限）") int severity,
        @Schema(description = "障碍类型编码") String typeCode,
        @Schema(description = "障碍类型名称") String typeName,
        @Schema(description = "事件当前状态") String eventStatus,
        @Schema(description = "处置单位 ID，待派单时为 null", nullable = true) Long orgId,
        @Schema(description = "处置单位名称，待派单时为 null", nullable = true) String orgName,
        @Schema(description = "处置时限") OffsetDateTime slaDeadline,
        @Schema(description = "是否超时（未办结且已过时限；按服务端当前时刻现算）") boolean overdue,
        @Schema(description = "该位置的复发次数，≥ 2 即反复点位") int recurrenceCount,
        @Schema(description = "建单时间") OffsetDateTime createdAt,
        @Schema(description = "派单时间", nullable = true) OffsetDateTime dispatchedAt,
        @Schema(description = "办结或取消时间", nullable = true) OffsetDateTime closedAt) {
}
