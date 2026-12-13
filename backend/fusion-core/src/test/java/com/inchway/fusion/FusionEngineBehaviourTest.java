package com.inchway.fusion;

import static com.inchway.fusion.Fixtures.A01;
import static com.inchway.fusion.Fixtures.A03;
import static com.inchway.fusion.Fixtures.NEW_USER;
import static com.inchway.fusion.Fixtures.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 融合规则的行为测试（规划 §6.2.2–§6.2.4）。 */
class FusionEngineBehaviourTest {

    private final VirtualClock clock = new VirtualClock(T0);
    private final FusionEngine engine = new FusionEngine(FusionParams.defaults(), clock);

    @Test
    @DisplayName("永久类型不衰减，也没有定时跃迁")
    void permanentTypeDoesNotDecay() {
        ObstacleEvent e = engine.newEvent(A03);
        engine.apply(e, Evidence.report(1, 0.9, 0.9));
        double p = engine.credibility(e);

        clock.advance(Duration.ofDays(365));
        assertEquals(p, engine.credibility(e), 1e-12);
        assertNull(e.nextTransitionAt());
    }

    @Test
    @DisplayName("迟滞：同样是 P ≈ 0.71，生效事件保持生效，疑似事件保持疑似")
    void hysteresisKeepsStatusBetweenThresholds() {
        ObstacleEvent active = engine.newEvent(A01);
        engine.apply(active, Evidence.reviewApprove());
        for (long user = 11; user <= 15; user++) {
            engine.apply(active, Evidence.deny(user, NEW_USER));
        }
        ObstacleEvent pending = engine.newEvent(A01);
        engine.apply(pending, Evidence.report(1, NEW_USER, 0.9));

        assertEquals(0.71, engine.credibility(active), 0.01);
        assertEquals(EventStatus.ACTIVE, active.status());
        assertEquals(0.71, engine.credibility(pending), 0.01);
        assertEquals(EventStatus.PENDING, pending.status());
    }

    @Test
    @DisplayName("一条强否认可以让生效事件连跳两级直接失效")
    void strongDenialCanExpireActiveEventInOneStep() {
        ObstacleEvent e = engine.newEvent(A01);
        engine.apply(e, Evidence.report(1, 0.9, 0.9));
        assertEquals(EventStatus.ACTIVE, e.status());

        EvidenceRecord r = engine.apply(e, Evidence.deny(2, 0.99));
        assertEquals(-3.0, r.deltaLogOdds(), 1e-12, "否认同样受 L_max 截断");
        assertEquals(EventStatus.EXPIRED, e.status());
        assertNull(e.nextTransitionAt());
    }

    @Test
    @DisplayName("信誉低于 0.5 的用户否认不起作用")
    void lowReputationDenialHasNoEffect() {
        ObstacleEvent e = engine.newEvent(A01);
        engine.apply(e, Evidence.report(1, NEW_USER, 0.9));
        double before = engine.credibility(e);

        EvidenceRecord r = engine.apply(e, Evidence.deny(2, 0.3));
        assertEquals(0, r.deltaLogOdds(), 1e-12);
        assertEquals(before, engine.credibility(e), 1e-12);
    }

    @Test
    @DisplayName("AI 认为照片里没有障碍时，上报本身会拉低可信度")
    void aiDisagreementLowersBelief() {
        ObstacleEvent e = engine.newEvent(A01);
        EvidenceRecord r = engine.apply(e, Evidence.report(1, NEW_USER, 0.1));

        assertTrue(r.deltaLogOdds() < 0);
        assertEquals(EventStatus.EXPIRED, e.status());
    }

    @Test
    @DisplayName("复核通过把疑似事件提到 0.95 以上并生效")
    void reviewApproveActivates() {
        ObstacleEvent e = engine.newEvent(A01);
        engine.apply(e, Evidence.report(1, NEW_USER, 0.9));
        engine.apply(e, Evidence.reviewApprove());

        assertEquals(0.95, engine.credibility(e), 1e-9);
        assertEquals(EventStatus.ACTIVE, e.status());
    }

    @Test
    @DisplayName("复核驳回结束事件，之后的证据要由关联层新建事件")
    void reviewRejectEndsEvent() {
        ObstacleEvent e = engine.newEvent(A01);
        engine.apply(e, Evidence.report(1, NEW_USER, 0.9));
        engine.apply(e, Evidence.reviewReject());

        assertEquals(EventStatus.REJECTED, e.status());
        assertTrue(engine.credibility(e) <= 0.05 + 1e-9);
        assertThrows(IllegalStateException.class, () -> engine.apply(e, Evidence.confirm(2, NEW_USER)));
    }

    @Test
    @DisplayName("工单验收通过：可信度设为 0.02，状态为已办结")
    void orderResolvedClosesEvent() {
        ObstacleEvent e = engine.newEvent(A01);
        engine.apply(e, Evidence.report(1, 0.9, 0.9));
        engine.apply(e, Evidence.orderResolved());

        assertEquals(EventStatus.RESOLVED, e.status());
        assertEquals(0.02, engine.credibility(e), 1e-9);
        assertNull(e.nextTransitionAt());
    }

    @Test
    @DisplayName("同一用户先上报再确认，确认按第 2 条证据打折；超过 24 小时后不再打折")
    void diversityDiscountAppliesAcrossKindsWithinWindow() {
        ObstacleEvent e = engine.newEvent(A03);
        engine.apply(e, Evidence.report(1, NEW_USER, 0.9));

        EvidenceRecord confirm = engine.apply(e, Evidence.confirm(1, NEW_USER));
        assertEquals(0.2, confirm.weight(), 1e-12);

        clock.advance(Duration.ofHours(25));
        EvidenceRecord later = engine.apply(e, Evidence.confirm(1, NEW_USER));
        assertEquals(1.0, later.weight(), 1e-12);
    }

    @Test
    @DisplayName("类型先验不低于失效阈值时拒绝建事件")
    void priorMustBeBelowExpiryThreshold() {
        TypeParams bad = new TypeParams("X01", Duration.ofHours(1), 0.5);
        assertThrows(IllegalArgumentException.class, () -> engine.newEvent(bad));
    }

    @Test
    @DisplayName("证据记录完整保留权重、变化量和处理后的状态")
    void evidenceRecordExplainsEachStep() {
        ObstacleEvent e = engine.newEvent(A01);
        EvidenceRecord r = engine.apply(e, Evidence.report(7, NEW_USER, 0.9));

        assertEquals(EvidenceKind.REPORT, r.kind());
        assertEquals(7L, r.userId());
        assertEquals(1.0, r.weight(), 1e-12);
        assertEquals(LogOdds.logit(0.3) + r.deltaLogOdds(), r.logOddsAfter(), 1e-12);
        assertEquals(EventStatus.PENDING, r.statusAfter());
        assertEquals(T0, r.createdAt());
        assertEquals(1, e.evidenceCount());
        assertEquals(T0, e.lastEvidenceAt());
    }
}
