package com.inchway.fusion;

import java.time.Duration;
import java.time.Instant;

/** 测试共用的类型和常量，半衰期取自分类表（规划 §3.3）。 */
final class Fixtures {

    static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    static final TypeParams A01 = TypeParams.of("A01", Duration.ofHours(2));
    static final TypeParams A03 = TypeParams.permanent("A03");
    static final TypeParams C02 = TypeParams.of("C02", Duration.ofDays(7));

    /** 新用户信誉 α₀ / (α₀ + β₀) = 0.6。 */
    static final double NEW_USER = 0.6;

    private Fixtures() {
    }

    static double hours(Duration d) {
        return d.toMillis() / 3_600_000.0;
    }
}
