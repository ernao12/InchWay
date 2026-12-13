package com.inchway.server.obstacle;

import com.inchway.fusion.EventStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;

/** 公众端的事件详情（FR-U05 附近障碍点进来、FR-U06 “还在吗？”）。坐标按请求声明的坐标系返回。 */
@Schema(description = "事件详情（公众端）")
public record EventDetailView(
        @Schema(description = "事件 ID") long id,
        @Schema(description = "类型编码", example = "A01") String typeCode,
        @Schema(description = "类型名称") String typeName,
        @Schema(description = "大类 A–E") String category,
        @Schema(description = "严重等级 1–5") int severity,
        @Schema(description = "状态：ACTIVE 生效、PENDING 待确认；EXPIRED、REJECTED、RESOLVED 表示已经结束") EventStatus status,
        @Schema(description = "当前可信度 P(t)，按请求时刻现算；已结束的事件是结束时的值") double credibility,
        @Schema(description = "经度") double lng,
        @Schema(description = "纬度") double lat,
        @Schema(description = "坐标系") String crs,
        @Schema(description = "独立上报人数") int reporterCount,
        @Schema(description = "确认“还在”的次数") int confirmCount,
        @Schema(description = "否认“没了”的次数") int denyCount,
        @Schema(description = "复发次数，≥ 2 即反复点位") int recurrenceCount,
        @Schema(description = "首次发现时间") OffsetDateTime firstSeenAt,
        @Schema(description = "最近一次证据的时间") OffsetDateTime lastEvidenceAt,
        @Schema(description = "预计结束时间（如施工期限）；没有为 null") OffsetDateTime expectedEndAt,
        @Schema(description = "我最近一次反馈；没反馈过为 null") MyFeedback myFeedback,
        @Schema(description = "我下一次可以反馈的时间；现在就可以为 null") OffsetDateTime nextFeedbackAt,
        @Schema(description = "要在离事件多少米以内才能反馈") double feedbackRadiusM) {

    /** 我最近一次反馈。 */
    @Schema(description = "我最近一次“还在吗？”反馈")
    public record MyFeedback(
            @Schema(description = "true 还在、false 没了") boolean stillThere,
            @Schema(description = "反馈时间") OffsetDateTime at) {
    }
}
