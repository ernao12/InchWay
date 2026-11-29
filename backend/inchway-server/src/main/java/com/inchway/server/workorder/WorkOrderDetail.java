package com.inchway.server.workorder;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;
import java.util.List;

/** 工单详情：概况、位置、流转记录（含整改照片）、同一位置的历史事件、当前用户能做的操作。坐标按请求的坐标系返回。 */
@Schema(description = "工单详情")
public record WorkOrderDetail(
        @Schema(description = "概况") WorkOrderSummary order,
        @Schema(description = "经度") double lng,
        @Schema(description = "纬度") double lat,
        @Schema(description = "坐标系") String crs,
        @Schema(description = "流转记录，按时间排序") List<WorkOrderLogView> logs,
        @Schema(description = "同一位置 30 米内、近 180 天的其他事件（反复点位醒目标出，FR-W05）") List<LocationHistory> history,
        @Schema(description = "当前用户现在能做的操作") List<WorkOrderAction> allowedActions) {

    /** 一条流转记录。 */
    @Schema(description = "工单流转记录")
    public record WorkOrderLogView(
            @Schema(description = "记录 ID") long id,
            @Schema(description = "操作") WorkOrderAction action,
            @Schema(description = "操作前状态；建单时为 null", nullable = true) WorkOrderStatus fromStatus,
            @Schema(description = "操作后状态") WorkOrderStatus toStatus,
            @Schema(description = "操作人；系统自动操作为 null", nullable = true) String operatorName,
            @Schema(description = "派单目标单位", nullable = true) String orgName,
            @Schema(description = "说明", nullable = true) String comment,
            @Schema(description = "整改照片的临时链接（15 分钟有效）", nullable = true) String photoUrl,
            @Schema(description = "时间") OffsetDateTime createdAt) {
    }

    /** 同一位置的历史事件。 */
    @Schema(description = "工单位置的历史事件")
    public record LocationHistory(
            @Schema(description = "事件 ID") long eventId,
            @Schema(description = "类型编码") String typeCode,
            @Schema(description = "类型名称") String typeName,
            @Schema(description = "状态") String status,
            @Schema(description = "首次发现时间") OffsetDateTime firstSeenAt,
            @Schema(description = "复发次数") int recurrenceCount,
            @Schema(description = "离工单位置的距离（米）") double distanceM) {
    }
}
