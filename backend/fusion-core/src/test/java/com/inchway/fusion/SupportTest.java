package com.inchway.fusion;

import static com.inchway.fusion.Fixtures.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 工具类和模块约束。 */
class SupportTest {

    @Test
    @DisplayName("logit 与 sigmoid 互为反函数，0 和 1 被截断而不是无穷大")
    void logOddsRoundTrip() {
        assertEquals(0, LogOdds.logit(0.5), 1e-15);
        for (double p : new double[] {0.02, 0.3, 0.6, 0.95}) {
            assertEquals(p, LogOdds.sigmoid(LogOdds.logit(p)), 1e-12);
        }
        assertEquals(LogOdds.logit(LogOdds.EPSILON), LogOdds.logit(0), 1e-12);
        assertEquals(1.0, LogOdds.sigmoid(1000), 1e-15);
        assertEquals(0.0, LogOdds.sigmoid(-1000), 1e-15);
        assertThrows(IllegalArgumentException.class, () -> LogOdds.logit(1.5));
    }

    @Test
    @DisplayName("虚拟时钟只能前进，换时区后共享同一个时间")
    void virtualClock() {
        VirtualClock clock = new VirtualClock(T0);
        Clock shanghai = clock.withZone(ZoneId.of("Asia/Shanghai"));

        clock.advance(Duration.ofHours(1));
        assertEquals(T0.plus(Duration.ofHours(1)), shanghai.instant());
        assertThrows(IllegalArgumentException.class, () -> clock.set(T0));
        assertThrows(IllegalArgumentException.class, () -> clock.advance(Duration.ofSeconds(-1)));
    }

    @Test
    @DisplayName("参数校验：阈值必须满足 θ_off < θ_keep < θ_on")
    void paramsValidation() {
        FusionParams d = FusionParams.defaults();
        assertThrows(IllegalArgumentException.class, () -> new FusionParams(
                0.6, 0.75, d.thetaOff(), d.wReport(), d.wAi(), d.wConfirm(), d.wDeny(), d.maxDelta(),
                d.gamma(), d.diversityWindow(), d.reviewApproveProb(), d.reviewRejectProb(),
                d.resolvedProb(), d.halfLifeAfterEnd(), d.maxExpectedEnd()));
    }

    @Test
    @DisplayName("fusion-core 不得依赖 Spring（AGENTS.md 铁律 3）")
    void noSpringOnClasspath() {
        assertThrows(ClassNotFoundException.class,
                () -> Class.forName("org.springframework.context.ApplicationContext"));
    }
}
