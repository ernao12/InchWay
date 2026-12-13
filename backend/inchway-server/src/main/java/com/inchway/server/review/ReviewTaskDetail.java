package com.inchway.server.review;

import com.inchway.server.report.ReportView;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/** 复核任务详情：照片、AI 结论、位置、上报者信誉、候选事件、相似图片（规划 §7.3 工作台中栏、右栏）。坐标按请求的坐标系返回。 */
@Schema(description = "复核任务详情")
public record ReviewTaskDetail(
        @Schema(description = "任务 ID") long id,
        @Schema(description = "REPORT：还没融合的上报（AI 识别失败）；EVENT：已融合的事件") String targetType,
        @Schema(description = "进入队列的原因") List<ReviewReason> reasons,
        @Schema(description = "OPEN 待复核、DONE 已处理") String status,
        @Schema(description = "复核结论，待复核时为 null", nullable = true) ReviewDecision decision,
        @Schema(description = "优先级") double priority,
        @Schema(description = "进入队列的时间") OffsetDateTime createdAt,
        @Schema(description = "触发复核的上报") ReviewReport report,
        @Schema(description = "上报者") ReviewReporter reporter,
        @Schema(description = "复核的事件；REPORT 类为 null", nullable = true) ReviewEvent event,
        @Schema(description = "附近 50 米内的其他活事件，可作为合并目标") List<ReviewCandidate> candidates,
        @Schema(description = "pHash 汉明距离 ≤ 8 的相似图片；不同用户的高度相似图片可能是盗图") List<ReviewSimilarPhoto> similarPhotos) {

    /** 触发复核的上报。 */
    @Schema(description = "复核任务的上报")
    public record ReviewReport(
            @Schema(description = "上报 ID") long id,
            @Schema(description = "上报状态") String status,
            @Schema(description = "经度") double lng,
            @Schema(description = "纬度") double lat,
            @Schema(description = "坐标系") String crs,
            @Schema(description = "定位精度（米）；上报者在地图上校正过的固定记为 5，不是手机给的精度", nullable = true) Double accuracyM,
            @Schema(description = "位置来源：GNSS 手机定位，MANUAL 上报者在地图上校正（FR-U03）", example = "GNSS", nullable = true)
            String locSource,
            @Schema(description = "上报时间") OffsetDateTime createdAt,
            @Schema(description = "上报者选的类型", nullable = true) String userTypeCode,
            @Schema(description = "上报者选的类型名称", nullable = true) String userTypeName,
            @Schema(description = "上报者选的严重等级", nullable = true) Integer userSeverity,
            @Schema(description = "预计结束日期", nullable = true) LocalDate reportedEndAt,
            @Schema(description = "AI 识别结果", nullable = true) ReportView.AiView ai,
            @Schema(description = "打码图的临时链接；AI 服务没处理到时为 null，只能申请看原图（会记审计）", nullable = true)
            String redactedPhotoUrl) {
    }

    /** 上报者及其信誉（§6.2.5）。 */
    @Schema(description = "复核任务的上报者")
    public record ReviewReporter(
            @Schema(description = "用户 ID") long userId,
            @Schema(description = "显示名") String displayName,
            @Schema(description = "信誉 r = α / (α + β)") double reliability,
            @Schema(description = "累计上报条数") long reportCount,
            @Schema(description = "被复核证实的次数") long approvedCount,
            @Schema(description = "被复核驳回的次数") long rejectedCount) {
    }

    /** 复核的事件。 */
    @Schema(description = "复核任务的事件")
    public record ReviewEvent(
            @Schema(description = "事件 ID") long id,
            @Schema(description = "类型编码") String typeCode,
            @Schema(description = "类型名称") String typeName,
            @Schema(description = "大类 A–E") String category,
            @Schema(description = "严重等级") int severity,
            @Schema(description = "状态") String status,
            @Schema(description = "当前可信度") double credibility,
            @Schema(description = "独立上报人数") int reporterCount,
            @Schema(description = "复发次数") int recurrenceCount,
            @Schema(description = "经度") double lng,
            @Schema(description = "纬度") double lat,
            @Schema(description = "首次发现时间") OffsetDateTime firstSeenAt,
            @Schema(description = "最近一次证据的时间") OffsetDateTime lastEvidenceAt) {
    }

    /** 附近的其他活事件。 */
    @Schema(description = "复核任务附近的候选事件")
    public record ReviewCandidate(
            @Schema(description = "事件 ID") long id,
            @Schema(description = "类型编码") String typeCode,
            @Schema(description = "类型名称") String typeName,
            @Schema(description = "状态") String status,
            @Schema(description = "当前可信度") double credibility,
            @Schema(description = "离上报位置的距离（米）") double distanceM,
            @Schema(description = "经度") double lng,
            @Schema(description = "纬度") double lat) {
    }

    /** 相似图片。 */
    @Schema(description = "复核任务的相似图片")
    public record ReviewSimilarPhoto(
            @Schema(description = "上报 ID") long reportId,
            @Schema(description = "是否同一个用户") boolean sameUser,
            @Schema(description = "pHash 汉明距离（0–64，越小越像）") int hammingDistance,
            @Schema(description = "上报时间") OffsetDateTime createdAt) {
    }
}
