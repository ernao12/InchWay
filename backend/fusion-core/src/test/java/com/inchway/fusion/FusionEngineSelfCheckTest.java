package com.inchway.fusion;

import static com.inchway.fusion.Fixtures.A01;
import static com.inchway.fusion.Fixtures.NEW_USER;
import static com.inchway.fusion.Fixtures.T0;
import static com.inchway.fusion.Fixtures.hours;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 规划 §6.2.8 “参数自检”的五个算例，参数改动后这些数字必须仍然成立或同步更新规划。 */
class FusionEngineSelfCheckTest {

    private final VirtualClock clock = new VirtualClock(T0);
    private final FusionEngine engine = new FusionEngine(FusionParams.defaults(), clock);

    @Test
    @DisplayName("新用户上报 A01、AI 0.9 → P ≈ 0.71，停在疑似")
    void newUserReportIsOnlySuspected() {
        ObstacleEvent e = engine.newEvent(A01);
        engine.apply(e, Evidence.report(1, NEW_USER, 0.9));

        assertEquals(0.706, engine.credibility(e), 0.001);
        assertEquals(EventStatus.PENDING, e.status());
    }

    @Test
    @DisplayName("20 分钟后另一名新用户同类上报、AI 0.85 → P ≈ 0.89，生效")
    void secondIndependentReportActivates() {
        ObstacleEvent e = engine.newEvent(A01);
        engine.apply(e, Evidence.report(1, NEW_USER, 0.9));
        clock.advance(Duration.ofMinutes(20));
        engine.apply(e, Evidence.report(2, NEW_USER, 0.85));

        assertEquals(0.894, engine.credibility(e), 0.001);
        assertEquals(EventStatus.ACTIVE, e.status());
        assertEquals(2, e.reporterCount());
    }

    @Test
    @DisplayName("高信誉用户单独上报、AI 0.9 → 触顶 L_max，P ≈ 0.90，生效")
    void trustedReporterHitsTheCap() {
        ObstacleEvent e = engine.newEvent(A01);
        EvidenceRecord r = engine.apply(e, Evidence.report(1, 0.9, 0.9));

        assertEquals(3.0, r.deltaLogOdds(), 1e-12);
        assertEquals(0.896, engine.credibility(e), 0.001);
        assertEquals(EventStatus.ACTIVE, e.status());
    }

    @Test
    @DisplayName("A01 从 P = 0.9 起无人确认 → 约 2.8 个半衰期（5.6 小时）后失效")
    void unconfirmedEventExpiresAfterAbout2Point8HalfLives() {
        ObstacleEvent e = ObstacleEvent.restore(A01, EventStatus.ACTIVE, LogOdds.logit(0.9), T0,
                T0, T0, null, null, List.of(), Set.of(1L));
        engine.reschedule(e);

        // 先跌破 θ_keep = 0.60：生效 → 疑似
        assertEquals(2.562, hours(Duration.between(T0, e.nextTransitionAt())), 0.001);
        clock.set(T0.plus(Duration.ofMinutes(150)));
        assertFalse(engine.tick(e).statusChanged(), "还没到跃迁时刻");
        clock.set(e.nextTransitionAt());
        assertTrue(engine.tick(e).statusChanged());
        assertEquals(EventStatus.PENDING, e.status());

        // 再跌破 θ_off = 0.40：疑似 → 失效
        assertEquals(5.569, hours(Duration.between(T0, e.nextTransitionAt())), 0.001);
        clock.set(e.nextTransitionAt());
        assertTrue(engine.tick(e).statusChanged());
        assertEquals(EventStatus.EXPIRED, e.status());
        assertEquals(0.40, engine.credibility(e), 0.001, "失效后冻结在失效时刻的值");
    }

    @Test
    @DisplayName("低信誉用户（r = 0.2）用相似照片连刷 5 次 → P ≈ 0.69，停在疑似")
    void lowReputationSpamStaysSuspected() {
        ObstacleEvent e = engine.newEvent(A01);
        for (int i = 0; i < 5; i++) {
            engine.apply(e, Evidence.report(9, 0.2, 0.9));
            clock.advance(Duration.ofSeconds(5));
        }

        assertEquals(0.69, engine.credibility(e), 0.005);
        assertEquals(EventStatus.PENDING, e.status());
        double[] expectedWeights = {1, 0.2, 0.04, 0.008, 0.0016};
        for (int i = 0; i < expectedWeights.length; i++) {
            assertEquals(expectedWeights[i], e.evidence().get(i).weight(), 1e-12, "第 " + (i + 1) + " 条的权重");
        }
        assertEquals(1, e.reporterCount());
    }
}
