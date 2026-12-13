package com.inchway.fusion;

import static com.inchway.fusion.LogOdds.logit;
import static com.inchway.fusion.LogOdds.sigmoid;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.LongRange;

/**
 * 融合引擎的属性测试（规划 §6.2、§10.3 W3）：随机生成证据序列（类型、信誉、AI 概率、时间间隔、半衰期都随机），
 * 检查对任何输入都必须成立的不变量。单个例子的行为在 FusionEngineBehaviourTest 里。
 */
class FusionEnginePropertiesTest {

    private static final double EPS = 1e-9;

    /** 一步：先过 gapSeconds 秒（期间到点的状态检查照常执行），再收到一条用户证据。 */
    record Step(EvidenceKind kind, long userId, double reliability, double aiProb, long gapSeconds) {

        Evidence evidence() {
            return switch (kind) {
                case REPORT -> Evidence.report(userId, reliability, aiProb);
                case CONFIRM -> Evidence.confirm(userId, reliability);
                case DENY -> Evidence.deny(userId, reliability);
                default -> throw new IllegalStateException(kind.name());
            };
        }
    }

    /** 跑完一段历史后的引擎和事件；records 是每条证据的融合记录。 */
    record Run(FusionEngine engine, VirtualClock clock, ObstacleEvent event, List<EvidenceRecord> records) {
    }

    @Provide
    Arbitrary<List<Step>> histories() {
        Arbitrary<Step> step = Combinators.combine(
                        Arbitraries.of(EvidenceKind.REPORT, EvidenceKind.REPORT, EvidenceKind.CONFIRM, EvidenceKind.DENY),
                        Arbitraries.longs().between(1, 6),
                        Arbitraries.doubles().between(0.02, 0.98),
                        Arbitraries.doubles().between(0.02, 0.98),
                        Arbitraries.longs().between(0, 8 * 3600))
                .as(Step::new);
        return step.list().ofMinSize(1).ofMaxSize(15);
    }

    @Provide
    Arbitrary<Long> halfLifeMinutes() {
        return Arbitraries.longs().between(60, 30L * 24 * 60);
    }

    @Property(tries = 300)
    void statusAlwaysMatchesHysteresisThresholds(@ForAll("histories") List<Step> steps,
                                                 @ForAll("halfLifeMinutes") long halfLife) {
        FusionParams p = FusionParams.defaults();
        VirtualClock clock = new VirtualClock(Fixtures.T0);
        FusionEngine engine = new FusionEngine(p, clock);
        ObstacleEvent e = engine.newEvent(TypeParams.of("T", Duration.ofMinutes(halfLife)));
        engine.apply(e, firstReport(steps.get(0)));
        assertConsistent(engine, p, e, clock.instant());
        for (Step s : steps.subList(1, steps.size())) {
            clock.advance(Duration.ofSeconds(s.gapSeconds()));
            engine.tick(e);
            assertConsistent(engine, p, e, clock.instant());
            if (!e.status().isLive()) {
                return;
            }
            engine.apply(e, s.evidence());
            assertConsistent(engine, p, e, clock.instant());
        }
    }

    @Property(tries = 300)
    void evidencePushesTheRightWayAndIsClipped(@ForAll("histories") List<Step> steps,
                                               @ForAll("halfLifeMinutes") long halfLife) {
        Run run = run(steps, halfLife);
        double maxDelta = run.engine().params().maxDelta();
        for (EvidenceRecord r : run.records()) {
            assertTrue(Math.abs(r.deltaLogOdds()) <= maxDelta + EPS, "单条证据的贡献被截断在 ±maxDelta 内");
            assertTrue(r.weight() > 0 && r.weight() <= 1, "同一用户的重复证据按 γ 折扣，权重在 (0, 1]");
            switch (r.kind()) {
                case CONFIRM -> assertTrue(r.deltaLogOdds() >= -EPS, "确认不会降低可信度");
                case DENY -> assertTrue(r.deltaLogOdds() <= EPS, "否认不会提高可信度");
                case REPORT -> {
                    if (r.reliability() >= 0.5 && r.aiProb() >= 0.5) {
                        assertTrue(r.deltaLogOdds() >= -EPS, "信誉和 AI 都倾向“有”时上报不会降低可信度");
                    }
                }
                default -> throw new IllegalStateException(r.kind().name());
            }
            if (r.kind() != EvidenceKind.REPORT && r.reliability() <= 0.5) {
                assertEquals(0, r.deltaLogOdds(), EPS, "信誉不高于 0.5 的确认或否认既不加分也不减分");
            }
        }
    }

    @Property(tries = 300)
    void decayMovesMonotonicallyTowardPriorWithoutOvershoot(@ForAll("histories") List<Step> steps,
                                                            @ForAll("halfLifeMinutes") long halfLife,
                                                            @ForAll @LongRange(min = 0, max = 60L * 24 * 3600) long t1,
                                                            @ForAll @LongRange(min = 0, max = 60L * 24 * 3600) long t2) {
        Run run = run(steps, halfLife);
        ObstacleEvent e = run.event();
        if (!e.status().isLive()) {
            return;
        }
        double l0 = logit(e.type().prior());
        double lk = e.logOdds();
        Instant a = e.logOddsAt().plusSeconds(Math.min(t1, t2));
        Instant b = e.logOddsAt().plusSeconds(Math.max(t1, t2));
        double la = run.engine().logOddsAt(e, a);
        double lb = run.engine().logOddsAt(e, b);
        assertTrue(Math.abs(lb - l0) <= Math.abs(la - l0) + EPS, "离先验越来越近");
        assertTrue(Math.abs(la - l0) <= Math.abs(lk - l0) + EPS, "不会比最近一次更新时离先验更远");
        assertTrue((la - l0) * (lk - l0) >= -EPS, "不会越过先验跑到另一侧");
        double pb = sigmoid(lb);
        assertTrue(pb > 0 && pb < 1, "可信度在 (0, 1) 内");
    }

    @Property(tries = 300)
    void analyticTransitionTimeIsExact(@ForAll("histories") List<Step> steps,
                                       @ForAll("halfLifeMinutes") long halfLife) {
        Run run = run(steps, halfLife);
        ObstacleEvent e = run.event();
        Instant next = e.nextTransitionAt();
        if (!e.status().isLive() || next == null) {
            return;
        }
        FusionParams p = run.engine().params();
        double threshold = e.status() == EventStatus.ACTIVE ? p.thetaKeep() : p.thetaOff();
        // 跃迁时刻之前一点点，可信度还在阈值以上：没有提前跃迁
        Instant justBefore = next.minusMillis(2);
        if (justBefore.isAfter(run.clock().instant())) {
            assertTrue(sigmoid(run.engine().logOddsAt(e, justBefore)) >= threshold - EPS,
                    "跃迁时刻之前不应跌破阈值");
        }
        // 到点检查时一定跃迁：没有漏掉或算晚
        EventStatus before = e.status();
        run.clock().set(next);
        TickOutcome outcome = run.engine().tick(e);
        assertTrue(outcome.statusChanged(), "到了解析求出的时刻，状态必须变化");
        assertTrue(e.status() != before);
    }

    // ---- 辅助 ----

    private static Run run(List<Step> steps, long halfLifeMinutes) {
        VirtualClock clock = new VirtualClock(Fixtures.T0);
        FusionEngine engine = new FusionEngine(FusionParams.defaults(), clock);
        ObstacleEvent e = engine.newEvent(TypeParams.of("T", Duration.ofMinutes(halfLifeMinutes)));
        List<EvidenceRecord> records = new java.util.ArrayList<>();
        records.add(engine.apply(e, firstReport(steps.get(0))));
        for (Step s : steps.subList(1, steps.size())) {
            clock.advance(Duration.ofSeconds(s.gapSeconds()));
            engine.tick(e);
            if (!e.status().isLive()) {
                break;
            }
            records.add(engine.apply(e, s.evidence()));
        }
        return new Run(engine, clock, e, records);
    }

    /** 事件总是随第一条上报一起建立（FusionService 里 newEvent 之后立刻融合这条上报），之前的先验状态不对外。 */
    private static Evidence firstReport(Step s) {
        return Evidence.report(s.userId(), s.reliability(), s.aiProb());
    }

    /** 迟滞状态机（§6.2.4）的不变量：生效时不低于 θ_keep，疑似时在 [θ_off, θ_on) 内，失效时低于 θ_off。 */
    private static void assertConsistent(FusionEngine engine, FusionParams p, ObstacleEvent e, Instant now) {
        double prob = sigmoid(engine.logOddsAt(e, now));
        switch (e.status()) {
            case ACTIVE -> assertTrue(prob >= p.thetaKeep() - EPS, "生效但可信度 " + prob + " 低于 θ_keep");
            case PENDING -> assertTrue(prob >= p.thetaOff() - EPS && prob < p.thetaOn() + EPS,
                    "疑似但可信度 " + prob + " 不在 [θ_off, θ_on) 内");
            case EXPIRED -> assertTrue(prob < p.thetaOff() + EPS, "失效但可信度 " + prob + " 不低于 θ_off");
            default -> {
            }
        }
    }
}
