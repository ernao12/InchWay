package com.inchway.fusion;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 融合后的障碍事件，对应 obstacle_event 表（规划 §5.3）。
 *
 * <p>只存最近一次更新时的 (ℓ_k, t_k)，当前可信度由 {@link FusionEngine} 惰性计算（§6.2.6）。
 * 状态只能由 {@link FusionEngine} 修改，所以这里的修改方法都是包内可见。
 */
public final class ObstacleEvent {

    private final TypeParams type;
    private final Instant firstSeenAt;
    private final List<EvidenceRecord> evidence;
    private final Set<Long> reporters;

    private EventStatus status;
    private double logOdds;
    private Instant logOddsAt;
    private Instant lastEvidenceAt;
    private Instant nextTransitionAt;
    private Instant expectedEndAt;

    ObstacleEvent(TypeParams type, double priorLogOdds, Instant now) {
        this(type, EventStatus.PENDING, priorLogOdds, now, now, null, null, null, List.of(), Set.of());
    }

    private ObstacleEvent(TypeParams type, EventStatus status, double logOdds, Instant logOddsAt,
                          Instant firstSeenAt, Instant lastEvidenceAt, Instant nextTransitionAt,
                          Instant expectedEndAt, List<EvidenceRecord> evidence, Set<Long> reporters) {
        this.type = Objects.requireNonNull(type, "type");
        this.status = Objects.requireNonNull(status, "status");
        this.logOdds = logOdds;
        this.logOddsAt = Objects.requireNonNull(logOddsAt, "logOddsAt");
        this.firstSeenAt = Objects.requireNonNull(firstSeenAt, "firstSeenAt");
        this.lastEvidenceAt = lastEvidenceAt;
        this.nextTransitionAt = nextTransitionAt;
        this.expectedEndAt = expectedEndAt;
        this.evidence = new ArrayList<>(Objects.requireNonNull(evidence, "evidence"));
        this.reporters = new HashSet<>(Objects.requireNonNull(reporters, "reporters"));
    }

    /**
     * 从持久化状态重建事件（服务端从数据库加载时使用）。
     *
     * <p>{@code recentEvidence} 至少要包含多样性折扣窗口（默认 24 小时）内的证据，否则同一用户的重复证据
     * 会被少打折。重建后如果参数有变化，调用 {@link FusionEngine#reschedule(ObstacleEvent)}。
     */
    public static ObstacleEvent restore(TypeParams type, EventStatus status, double logOdds, Instant logOddsAt,
                                        Instant firstSeenAt, Instant lastEvidenceAt, Instant nextTransitionAt,
                                        Instant expectedEndAt, List<EvidenceRecord> recentEvidence,
                                        Set<Long> reporters) {
        return new ObstacleEvent(type, status, logOdds, logOddsAt, firstSeenAt, lastEvidenceAt,
                nextTransitionAt, expectedEndAt, recentEvidence, reporters);
    }

    public TypeParams type() {
        return type;
    }

    public EventStatus status() {
        return status;
    }

    /** 最近一次更新时的对数几率 ℓ_k（不含之后的衰减；当前值用 {@link FusionEngine#logOddsAt}）。 */
    public double logOdds() {
        return logOdds;
    }

    /** ℓ_k 对应的时刻 t_k。 */
    public Instant logOddsAt() {
        return logOddsAt;
    }

    public Instant firstSeenAt() {
        return firstSeenAt;
    }

    public Instant lastEvidenceAt() {
        return lastEvidenceAt;
    }

    /** 解析求出的下一次状态检查时刻；永久类型或已结束的事件为 null。 */
    public Instant nextTransitionAt() {
        return nextTransitionAt;
    }

    /** 预计结束时间（如施工期限）；没有则为 null。 */
    public Instant expectedEndAt() {
        return expectedEndAt;
    }

    /** 已处理的证据（只读）。 */
    public List<EvidenceRecord> evidence() {
        return Collections.unmodifiableList(evidence);
    }

    public int evidenceCount() {
        return evidence.size();
    }

    /** 独立上报人数。 */
    public int reporterCount() {
        return reporters.size();
    }

    void update(double newLogOdds, Instant at, EventStatus newStatus) {
        this.logOdds = newLogOdds;
        this.logOddsAt = Objects.requireNonNull(at, "at");
        this.status = Objects.requireNonNull(newStatus, "status");
    }

    void recordEvidence(EvidenceRecord record) {
        evidence.add(record);
        lastEvidenceAt = record.createdAt();
        if (record.kind() == EvidenceKind.REPORT && record.userId() != null) {
            reporters.add(record.userId());
        }
    }

    void setNextTransitionAt(Instant t) {
        this.nextTransitionAt = t;
    }

    void setExpectedEndAt(Instant t) {
        this.expectedEndAt = t;
    }
}
