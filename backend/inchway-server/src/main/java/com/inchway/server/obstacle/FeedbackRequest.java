package com.inchway.server.obstacle;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

/** “还在吗？”反馈（FR-U06）。位置只用来核对反馈人是否在附近，不存库（SEC-05、SEC-11 数据最小化）。 */
@Schema(description = "“还在吗？”反馈")
public record FeedbackRequest(
        @Schema(description = "true：还在；false：没了", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = "请选择“还在”或“没了”") Boolean stillThere,
        @Schema(description = "反馈人当前位置的经度", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = "缺少当前位置") @DecimalMin("-180") @DecimalMax("180") Double lng,
        @Schema(description = "反馈人当前位置的纬度", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = "缺少当前位置") @DecimalMin("-90") @DecimalMax("90") Double lat,
        @Schema(description = "坐标系：GCJ02（默认）或 WGS84") String crs) {
}
