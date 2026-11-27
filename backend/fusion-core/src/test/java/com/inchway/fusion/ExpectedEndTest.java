package com.inchway.fusion;

import static com.inchway.fusion.Fixtures.C02;
import static com.inchway.fusion.Fixtures.T0;
import static com.inchway.fusion.Fixtures.hours;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 有期限的事件（如 C02 施工围挡）按预计结束时间衰减（规划 §6.2.3，v1.8 新增）。 */
class ExpectedEndTest {

    private final VirtualClock clock = new VirtualClock(T0);
    private final FusionEngine engine = new FusionEngine(FusionParams.defaults(), clock);

    private ObstacleEvent activeConstruction() {
        ObstacleEvent e = engine.newEvent(C02);
        engine.apply(e, Evidence.report(1, 0.9, 0.9));
        assertEquals(EventStatus.ACTIVE, e.status());
        return e;
    }

    @Test
    @DisplayName("到期前不衰减，下一次检查点就是到期时刻")
    void noDecayBeforeExpectedEnd() {
        ObstacleEvent e = activeConstruction();
        double p = engine.credibility(e);
        Instant end = T0.plus(Duration.ofDays(3));
        engine.setExpectedEnd(e, end);

        assertEquals(end, e.nextTransitionAt());
        clock.advance(Duration.ofDays(2));
        assertEquals(p, engine.credibility(e), 1e-12);
    }

    @Test
    @DisplayName("到期后按 24 小时半衰期快速衰减，并提示进入主动求证")
    void fastDecayAfterExpectedEnd() {
        ObstacleEvent e = activeConstruction();
        Instant end = T0.plus(Duration.ofDays(3));
        engine.setExpectedEnd(e, end);

        clock.set(end);
        TickOutcome atEnd = engine.tick(e);
        assertTrue(atEnd.expectedEndReached());
        assertFalse(atEnd.statusChanged());

        // ℓ_k − ℓ₀ = L_max = 3；跌破 0.60 需要 log₂(3 / (logit 0.6 − ℓ₀)) ≈ 1.26 个半衰期 ≈ 30.2 小时
        assertEquals(30.24, hours(Duration.between(end, e.nextTransitionAt())), 0.01);
        clock.advance(Duration.ofHours(24));
        assertEquals(LogOdds.sigmoid(LogOdds.logit(0.3) + 1.5), engine.credibility(e), 1e-9, "过了一个 T½_end");

        clock.set(e.nextTransitionAt());
        assertTrue(engine.tick(e).statusChanged());
        assertEquals(EventStatus.PENDING, e.status());
    }

    @Test
    @DisplayName("没有期限时按类型半衰期 7 天衰减，跌破 0.60 要 8 天多")
    void withoutExpectedEndUsesTypeHalfLife() {
        ObstacleEvent e = activeConstruction();
        assertEquals(8.82, hours(Duration.between(T0, e.nextTransitionAt())) / 24, 0.01);
    }

    @Test
    @DisplayName("预计结束时间最长取首次发现后 90 天")
    void expectedEndIsCapped() {
        ObstacleEvent e = activeConstruction();
        engine.setExpectedEnd(e, T0.plus(Duration.ofDays(200)));

        assertEquals(T0.plus(Duration.ofDays(90)), e.expectedEndAt());
    }

    @Test
    @DisplayName("到期前否认照常生效")
    void denialStillWorksBeforeExpectedEnd() {
        ObstacleEvent e = activeConstruction();
        engine.setExpectedEnd(e, T0.plus(Duration.ofDays(30)));
        clock.advance(Duration.ofDays(1));

        engine.apply(e, Evidence.deny(2, 0.9));
        engine.apply(e, Evidence.deny(3, 0.9));
        assertEquals(EventStatus.EXPIRED, e.status());
    }

    @Test
    @DisplayName("取消期限后恢复按类型半衰期衰减，已经发生的衰减不被改写")
    void clearingExpectedEndRestoresTypeHalfLife() {
        ObstacleEvent e = activeConstruction();
        engine.setExpectedEnd(e, T0.plus(Duration.ofDays(1)));
        clock.set(T0.plus(Duration.ofDays(2)));
        double decayed = engine.credibility(e);
        assertTrue(decayed < 0.896, "到期后已经衰减了一天");

        engine.setExpectedEnd(e, null);
        assertEquals(decayed, engine.credibility(e), 1e-12);
        clock.advance(Duration.ofDays(7));
        double l0 = LogOdds.logit(0.3);
        double expected = LogOdds.sigmoid(l0 + (LogOdds.logit(decayed) - l0) / 2);
        assertEquals(expected, engine.credibility(e), 1e-9, "之后按 C02 的 7 天半衰期衰减");
    }
}
