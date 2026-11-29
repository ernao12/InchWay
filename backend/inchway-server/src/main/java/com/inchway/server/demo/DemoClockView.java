package com.inchway.server.demo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;

/** 演示时钟状态（FR-W11）。 */
@Schema(description = "演示时钟状态")
public record DemoClockView(
        @Schema(description = "是否启用了演示时钟（DEMO_CLOCK_ENABLED=true）") boolean enabled,
        @Schema(description = "倍速，1 表示和真实时间一样快") long speed,
        @Schema(description = "服务端当前时刻（演示时间）") OffsetDateTime now,
        @Schema(description = "演示时间比真实时间快了多少秒") long offsetSeconds) {
}
