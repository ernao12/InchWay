package com.inchway.server.report;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.time.OffsetDateTime;

/** 上报（草稿）的接口视图。坐标按请求声明的坐标系返回。 */
@Schema(description = "上报")
public record ReportView(
        @Schema(description = "上报 ID") long id,
        @Schema(description = "状态：AI_PENDING 识别中、AI_DONE 已识别、AI_FAILED 识别失败、IN_REVIEW 已提交、等待人工复核、SUBMITTED 已提交（新事件）、MERGED 已提交（合并进已有事件）、REJECTED 复核未通过")
        String status,
        @Schema(description = "经度") double lng,
        @Schema(description = "纬度") double lat,
        @Schema(description = "坐标系", example = "GCJ02") String crs,
        @Schema(description = "定位精度（米）；在地图上校正过的记为点选的误差 5 米", nullable = true) Double accuracyM,
        @Schema(description = "位置来源：GNSS 手机定位，MANUAL 用户在地图上校正（FR-U03）", example = "GNSS", nullable = true)
        String locSource,
        @Schema(description = "AI 识别结果；识别中为 null", nullable = true) AiView ai,
        @Schema(description = "用户确认后的类型", nullable = true) String userTypeCode,
        @Schema(description = "用户确认后的严重等级", nullable = true) Integer userSeverity,
        @Schema(description = "预计结束日期（如施工期限）", nullable = true) LocalDate expectedEndDate,
        @Schema(description = "关联的事件 ID，提交后才有", nullable = true) Long eventId,
        @Schema(description = "照片的临时链接（15 分钟有效）：本人看到原图；审核员等非本人看到打码图，没有打码图时为空"
                + "（原图在复核工作台申请，记审计）", nullable = true) String photoUrl,
        @Schema(description = "创建时间") OffsetDateTime createdAt,
        @Schema(description = "这条上报帮助路线绕开障碍的次数（FR-U04）；只有“我的上报”列表返回，其余接口为 null", nullable = true)
        Long detourCount) {

    /** AI 识别结果。 */
    @Schema(description = "AI 识别结果")
    public record AiView(
            @Schema(description = "识别是否失败（失败时用户仍可自己选类型提交）") boolean failed,
            @Schema(description = "照片里是否有障碍", nullable = true) Boolean obstaclePresent,
            @Schema(description = "照片里有障碍的概率", nullable = true) Double obstacleProb,
            @Schema(description = "建议的类型", example = "A01", nullable = true) String typeCode,
            @Schema(description = "建议的严重等级", nullable = true) Integer severity,
            @Schema(description = "一句话描述", nullable = true) String description,
            @Schema(description = "来源：mock、python、qwen、glm、doubao", nullable = true) String provider,
            @Schema(description = "模型", nullable = true) String model) {
    }
}
