package com.inchway.server.demo;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/** 调整演示时钟；几项可以组合，按“先复位、再向前跳、再设倍速”的顺序执行。 */
@Schema(description = "调整演示时钟")
public record DemoClockRequest(
        @Schema(description = "新倍速 1–86400（如 1、60、3600）；不填不改", example = "3600") @Min(1) @Max(86_400)
        Long speed,
        @Schema(description = "向前跳多少秒（0–2592000，即 30 天）；不填不跳", example = "3600") @Min(0) @Max(2_592_000)
        Long advanceSeconds,
        @Schema(description = "true 表示先复位到真实时间、倍速 ×1") Boolean reset) {
}
