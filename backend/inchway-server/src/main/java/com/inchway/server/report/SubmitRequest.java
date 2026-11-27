package com.inchway.server.report;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.time.LocalDate;

/** 提交草稿：用户确认或修正 AI 的结论。 */
@Schema(description = "提交上报")
public record SubmitRequest(
        @Schema(description = "障碍类型编码", example = "A01") @NotBlank(message = "请选择障碍类型") String typeCode,
        @Schema(description = "严重等级 1–5，不填用类型的默认等级") @Min(1) @Max(5) Integer severity,
        @Schema(description = "预计结束日期（施工围挡等有期限的障碍可填，北京时间当天结束）") LocalDate expectedEndDate) {
}
