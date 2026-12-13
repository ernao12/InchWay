package com.inchway.fusion;

import static com.inchway.fusion.LogOdds.logit;
import static com.inchway.fusion.LogOdds.sigmoid;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * 可信度融合引擎（规划 §6.2）：对数几率融合 + 类型半衰期衰减 + 迟滞状态机。
 *
 * <p>纯 Java，不依赖 Spring；时间只从注入的 {@link Clock} 读取（AGENTS.md 铁律 2、3），
 * 所以生产环境和仿真程序（虚拟时间）运行的是同一份代码。
 *
 * <p>不是线程安全的：同一事件的并发更新由服务端用乐观锁串行化（obstacle_event.version）。
 */
public final class FusionEngine {

    /** 跃迁时刻多留的余量，保证到点检查时确实已经跌破阈值，不受浮点误差影响。 */
    private static final Duration TRANSITION_MARGIN = Duration.ofMillis(1);

    private final FusionParams params;
    private final Clock clock;

    public FusionEngine(FusionParams params, Clock clock) {
        this.params = Objects.requireNonNull(params, "params");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public FusionParams params() {
        return params;
    }

    /** 新建事件：信念从类型先验开始，状态为疑似。 */
    public ObstacleEvent newEvent(TypeParams type) {
        Objects.requireNonNull(type, "type");
        if (type.prior() >= params.thetaOff()) {
            throw new IllegalArgumentException("类型 " + type.code() + " 的先验 " + type.prior()
                    + " 不低于失效阈值 " + params.thetaOff() + "，没有新证据时事件将永远不会失效");
        }
        return new ObstacleEvent(type, logit(type.prior()), clock.instant());
    }

    /** 当前可信度 P(t)。已结束的事件返回结束时的值。 */
    public double credibility(ObstacleEvent e) {
        return sigmoid(logOddsAt(e, clock.instant()));
    }

    /**
     * 时刻 t 的对数几率（规划 §6.2.3）：ℓ(t) = ℓ₀ + (ℓ_k − ℓ₀) × 2^(−(t − t_k) / T½)。
     *
     * <p>永久类型不衰减；有预计结束时间的事件到期前不衰减，到期后按 T½_end 衰减。
     */
    public double logOddsAt(ObstacleEvent e, Instant t) {
        Objects.requireNonNull(e, "event");
        Objects.requireNonNull(t, "t");
        if (!e.status().isLive()) {
            return e.logOdds();
        }
        Decay decay = decayOf(e);
        if (decay == null || !t.isAfter(decay.start())) {
            return e.logOdds();
        }
        double l0 = logit(e.type().prior());
        double halfLives = seconds(Duration.between(decay.start(), t)) / seconds(decay.halfLife());
        return l0 + (e.logOdds() - l0) * Math.pow(2, -halfLives);
    }

    /**
     * 融合一条证据（规划 §6.2.2、§6.2.6）：先把旧信念衰减到当前时刻，再加上本条证据的贡献，
     * 然后按迟滞阈值更新状态、解析求出下一次跃迁时刻。
     *
     * @throws IllegalStateException 事件已结束；结束后的新证据应由关联层新建事件（§6.2.1）
     */
    public EvidenceRecord apply(ObstacleEvent e, Evidence x) {
        Objects.requireNonNull(e, "event");
        Objects.requireNonNull(x, "evidence");
        if (!e.status().isLive()) {
            throw new IllegalStateException("事件已结束（" + e.status() + "），新证据应由关联层新建事件（§6.2.1）");
        }
        Instant now = clock.instant();
        double before = logOddsAt(e, now);
        double weight = 1.0;
        double after;
        EventStatus status;
        switch (x.kind()) {
            case REPORT, CONFIRM, DENY -> {
                weight = diversityWeight(e, x.userId(), now);
                after = before + clip(userDelta(x) * weight);
                status = settle(e.status(), sigmoid(after));
            }
            case REVIEW_APPROVE -> {
                after = Math.max(before, logit(params.reviewApproveProb()));
                status = settle(e.status(), sigmoid(after));
            }
            case REVIEW_REJECT -> {
                after = Math.min(before, logit(params.reviewRejectProb()));
                status = EventStatus.REJECTED;
            }
            case ORDER_RESOLVED -> {
                after = logit(params.resolvedProb());
                status = EventStatus.RESOLVED;
            }
            default -> throw new IllegalArgumentException("未知证据类型：" + x.kind());
        }
        e.update(after, now, status);
        EvidenceRecord record = new EvidenceRecord(x.kind(), x.userId(), x.reliability(), x.aiProb(),
                weight, after - before, after, status, now);
        e.recordEvidence(record);
        e.setNextTransitionAt(solveNextTransition(e, now));
        return record;
    }

    /**
     * 定时检查：到了 {@link ObstacleEvent#nextTransitionAt()} 就按当前可信度更新状态，并求下一次检查时刻。
     * 服务端每分钟对 {@code next_transition_at <= now} 的事件调用一次（走索引，不扫全表）。
     */
    public TickOutcome tick(ObstacleEvent e) {
        Objects.requireNonNull(e, "event");
        Instant next = e.nextTransitionAt();
        Instant now = clock.instant();
        if (!e.status().isLive() || next == null || now.isBefore(next)) {
            return TickOutcome.nothing(e.status());
        }
        boolean endReached = e.expectedEndAt() != null && next.equals(e.expectedEndAt());
        EventStatus before = e.status();
        double current = logOddsAt(e, now);
        EventStatus after = settle(before, sigmoid(current));
        // 指数衰减是无记忆的：把 (ℓ, t) 落到当前时刻，之后的曲线不变；结束的事件也因此冻结在结束时的值
        e.update(current, now, after);
        e.setNextTransitionAt(solveNextTransition(e, now));
        return new TickOutcome(after != before, endReached, after);
    }

    /**
     * 设置预计结束时间（如施工期限，规划 §6.2.3）。最长取首次发现后 {@link FusionParams#maxExpectedEnd()}，
     * 防止错填或恶意填写让事件长期不衰减；传 null 表示取消，恢复按类型半衰期衰减。
     */
    public void setExpectedEnd(ObstacleEvent e, Instant end) {
        Objects.requireNonNull(e, "event");
        if (!e.status().isLive()) {
            throw new IllegalStateException("事件已结束（" + e.status() + "）");
        }
        Instant now = clock.instant();
        // 先把已经发生的衰减落定：修改期限只影响将来，不能改写过去
        e.update(logOddsAt(e, now), now, e.status());
        Instant capped = null;
        if (end != null) {
            Instant cap = e.firstSeenAt().plus(params.maxExpectedEnd());
            capped = end.isAfter(cap) ? cap : end;
        }
        e.setExpectedEndAt(capped);
        e.setNextTransitionAt(solveNextTransition(e, now));
    }

    /** 按当前参数重新求解下一次跃迁时刻：从数据库重建事件后、或在线调整参数后调用。 */
    public void reschedule(ObstacleEvent e) {
        Objects.requireNonNull(e, "event");
        e.setNextTransitionAt(solveNextTransition(e, clock.instant()));
    }

    // ---------------------------------------------------------------- 内部计算

    /** 用户证据的原始贡献：上报 = w_u·max(0, logit r) + w_a·logit a；确认 = w_c·max(0, logit r)；否认取负。 */
    private double userDelta(Evidence x) {
        // 信誉低于 0.5 的用户既不加分也不减分，只靠照片本身（AI 项）说话
        double trust = Math.max(0, logit(x.reliability()));
        return switch (x.kind()) {
            case REPORT -> params.wReport() * trust + params.wAi() * logit(x.aiProb());
            case CONFIRM -> params.wConfirm() * trust;
            case DENY -> -params.wDeny() * trust;
            default -> throw new IllegalArgumentException("不是用户证据：" + x.kind());
        };
    }

    /** 同一用户在窗口内对同一事件的第 k 条证据，权重为 γ^(k−1)。 */
    private double diversityWeight(ObstacleEvent e, Long userId, Instant now) {
        Instant from = now.minus(params.diversityWindow());
        long previous = e.evidence().stream()
                .filter(r -> userId.equals(r.userId()) && r.createdAt().isAfter(from))
                .count();
        return Math.pow(params.gamma(), previous);
    }

    private double clip(double delta) {
        return Math.max(-params.maxDelta(), Math.min(params.maxDelta(), delta));
    }

    /**
     * 迟滞状态机（规划 §6.2.4）：疑似 → 生效需达到 θ_on，生效 → 疑似需跌破 θ_keep，疑似 → 失效需跌破 θ_off。
     * 一条强证据可能连跳两级（生效 → 疑似 → 失效），所以循环到稳定为止。
     */
    private EventStatus settle(EventStatus current, double p) {
        EventStatus s = current;
        while (true) {
            EventStatus next = switch (s) {
                case PENDING -> p >= params.thetaOn() ? EventStatus.ACTIVE
                        : p < params.thetaOff() ? EventStatus.EXPIRED : EventStatus.PENDING;
                case ACTIVE -> p < params.thetaKeep() ? EventStatus.PENDING : EventStatus.ACTIVE;
                default -> s;
            };
            if (next == s) {
                return s;
            }
            s = next;
        }
    }

    /**
     * 解析求解下一次跃迁时刻（规划 §6.2.6）：t* = 起点 + T½ × log₂[(ℓ_k − ℓ₀) / (logit θ − ℓ₀)]。
     * 生效事件求跌破 θ_keep 的时刻，疑似事件求跌破 θ_off 的时刻；有期限且未到期时先返回到期时刻。
     */
    private Instant solveNextTransition(ObstacleEvent e, Instant now) {
        if (!e.status().isLive()) {
            return null;
        }
        Instant end = e.expectedEndAt();
        if (end != null && now.isBefore(end)) {
            return end;
        }
        Decay decay = decayOf(e);
        if (decay == null) {
            return null;
        }
        double threshold = e.status() == EventStatus.ACTIVE ? params.thetaKeep() : params.thetaOff();
        double l0 = logit(e.type().prior());
        double lt = logit(threshold);
        double lk = e.logOdds();
        if (lk <= lt) {
            return decay.start();
        }
        double halfLives = Math.log((lk - l0) / (lt - l0)) / Math.log(2);
        long nanos = (long) Math.ceil(halfLives * decay.halfLife().toNanos());
        return decay.start().plusNanos(nanos).plus(TRANSITION_MARGIN);
    }

    /** 当前适用的衰减：起点和半衰期；不衰减时返回 null。 */
    private Decay decayOf(ObstacleEvent e) {
        Instant end = e.expectedEndAt();
        if (end != null) {
            Instant start = e.logOddsAt().isAfter(end) ? e.logOddsAt() : end;
            return new Decay(start, params.halfLifeAfterEnd());
        }
        if (e.type().isPermanent()) {
            return null;
        }
        return new Decay(e.logOddsAt(), e.type().halfLife());
    }

    private static double seconds(Duration d) {
        return d.getSeconds() + d.getNano() / 1e9;
    }

    private record Decay(Instant start, Duration halfLife) {
    }
}
