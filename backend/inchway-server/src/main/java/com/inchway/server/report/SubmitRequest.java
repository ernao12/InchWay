package com.inchway.server.report;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.time.LocalDate;

/** 提交草稿：用户确认或修正 AI 的结论，可以顺带在地图上校正位置（FR-U03）。 */
@Schema(description = "提交上报")
public record SubmitRequest(
        @Schema(description = "障碍类型编码", example = "A01") @NotBlank(message = "请选择障碍类型") String typeCode,
        @Schema(description = "严重等级 1–5，不填用类型的默认等级") @Min(1) @Max(5) Integer severity,
        @Schema(description = "预计结束日期（施工围挡等有期限的障碍可填）：只能选今天到 90 天以内，北京时间当天结束") LocalDate expectedEndDate,
        @Schema(description = "在地图上校正后的经度；不校正时不填，用建草稿时的定位点。要和 lat 同时给，离定位点不超过 200 米",
                nullable = true)
        @DecimalMin("-180") @DecimalMax("180") Double lng,
        @Schema(description = "在地图上校正后的纬度", nullable = true) @DecimalMin("-90") @DecimalMax("90") Double lat,
        @Schema(description = "lng、lat 的坐标系：GCJ02（默认）或 WGS84", example = "GCJ02", nullable = true) String crs) {
}
