package com.inchway.server.obstacle;

import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.geo.LngLat;
import com.inchway.fusion.EventStatus;
import com.inchway.fusion.Evidence;
import com.inchway.fusion.EvidenceRecord;
import com.inchway.fusion.FusionEngine;
import com.inchway.fusion.ObstacleEvent;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 把证据融合进事件（规划 §6.2）：先找可关联的活事件（§6.2.1），有就合并，没有就新建（并判断是否复发），
 * 然后交给 fusion-core 计算可信度和状态。并发冲突（乐观锁）时最多重试 3 次。
 *
 * <p>各方法自己开事务；调用方已有事务时加入调用方的事务，让融合和“标记上报已提交”“关闭复核任务”等写入一起成败。
 * 冲突重试前都没有写入，所以在调用方的事务里重试也安全。
 *
 * <p>每次成功写入后发布 {@link EventUpdated}（同一事务里同步处理），工单模块据此建单或取消。
 */
@Service
public class FusionService {

    /** 复发窗口：90 天内同一位置失效或办结过的同类事件（§6.2.8）。 */
    static final Duration RECURRENCE_WINDOW = Duration.ofDays(90);

    /** AI 识别失败的上报，AI 项按 0.5 计（不加分也不减分）。 */
    static final double NEUTRAL_AI_PROB = 0.5;

    private static final int MAX_ATTEMPTS = 3;

    private final EventRepository events;
    private final FusionEngine engine;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final ApplicationEventPublisher publisher;

    public FusionService(EventRepository events, FusionEngine engine, TransactionTemplate tx, Clock clock,
                         ApplicationEventPublisher publisher) {
        this.events = events;
        this.engine = engine;
        this.tx = tx;
        this.clock = clock;
        this.publisher = publisher;
    }

    /**
     * 融合一条提交的上报。
     *
     * @param reportId    上报 ID，记进证据
     * @param userId      上报者
     * @param point       WGS-84 位置
     * @param accuracyM   定位精度（米），决定关联半径 max(15 m, 2σ)
     * @param typeCode    用户确认或修正后的类型
     * @param severity    用户确认或修正后的严重等级
     * @param aiProb      AI 判断“照片里有障碍”的概率
     * @param reliability 上报者信誉 r_u
     * @param expectedEnd 预计结束时间（如施工期限）；只对会衰减的类型生效
     */
    public FusionOutcome fuseReport(long reportId, long userId, LngLat point, Double accuracyM, String typeCode,
                                    int severity, double aiProb, double reliability, Instant expectedEnd) {
        EventRepository.TypeInfo type = requireType(typeCode);
        List<Evidence> evidence = List.of(Evidence.report(userId, reliability, aiProb));
        return withRetry(() -> tx.execute(status ->
                fuseOnce(reportId, point, accuracyM, type, severity, evidence, expectedEnd, null)));
    }

    /**
     * 复核通过一条还没融合的上报（AI 识别失败的上报，规划 v1.14）：以“复核通过”证据建立或合并事件。
     *
     * <p>先加复核证据、再加上报证据：复核把可信度拉到至少 0.95，上报证据（AI 项为中性的 0.5）再记下上报人。
     * 顺序反过来的话，新用户单独上报的可信度只有 0.391，事件会在加复核证据之前就失效。
     *
     * @param mergeIntoEventId 审核员指定合并进的事件（必须还活着）；null 表示按关联规则找候选或新建
     */
    public FusionOutcome fuseApprovedReport(long reportId, long userId, LngLat point, Double accuracyM,
                                            String typeCode, int severity, double reliability, Instant expectedEnd,
                                            Long mergeIntoEventId) {
        EventRepository.TypeInfo type = requireType(typeCode);
        List<Evidence> evidence = List.of(Evidence.reviewApprove(),
                Evidence.report(userId, reliability, NEUTRAL_AI_PROB));
        return withRetry(() -> tx.execute(status ->
                fuseOnce(reportId, point, accuracyM, type, severity, evidence, expectedEnd, mergeIntoEventId)));
    }

    /**
     * 复核已融合的事件（§6.2.2）：通过 ℓ ← max(ℓ, logit 0.95)，驳回 ℓ ← min(ℓ, logit 0.05) 并置为 REJECTED。
     * 审核员改了类型或严重度时先更新事件（衰减参数随类型改变）。事件已经结束时不改动事件，返回 empty。
     *
     * @param typeCode 审核员确认的类型；null 表示不改
     * @param severity 审核员确认的严重等级；null 表示不改
     */
    public Optional<FusionOutcome> applyReview(long eventId, long reportId, boolean approve, String typeCode,
                                               Integer severity) {
        if (typeCode != null) {
            requireType(typeCode);
        }
        return withRetry(() -> tx.execute(status -> {
            EventRepository.EventRow row = events.findById(eventId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "事件不存在"));
            if (!isLive(row.status())) {
                return Optional.empty();
            }
            boolean retype = approve && typeCode != null && !typeCode.equals(row.typeCode());
            boolean resize = approve && severity != null && severity != row.severity();
            if (retype || resize) {
                events.updateTypeAndSeverity(eventId, retype ? typeCode : row.typeCode(),
                        resize ? severity : row.severity());
                row = events.findById(eventId).orElseThrow();
            }
            Instant now = clock.instant();
            ObstacleEvent e = events.toDomain(row, engine.params().diversityWindow(), now);
            EvidenceRecord record = engine.apply(e, approve ? Evidence.reviewApprove() : Evidence.reviewReject());
            // 冲突时直接重试：这之前没有写入（改类那一步已持有行锁，不会冲突），所以也能在调用方的事务里运行
            if (!events.update(row, e, 1, row.severity())) {
                return null;
            }
            events.insertEvidence(eventId, record, reportId);
            publisher.publishEvent(new EventUpdated(eventId, EventStatus.valueOf(row.status()), e.status(),
                    row.severity(), row.typeCode()));
            return Optional.of(new FusionOutcome(eventId, true, e.status(), engine.credibility(e),
                    row.recurrenceCount()));
        }));
    }

    /**
     * 工单验收通过（§6.2.2）：ℓ ← logit 0.02，事件转为 RESOLVED。事件已经结束时不改动事件，返回 empty。
     */
    public Optional<FusionOutcome> resolveByOrder(long eventId) {
        return withRetry(() -> tx.execute(status -> {
            EventRepository.EventRow row = events.findById(eventId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "事件不存在"));
            if (!isLive(row.status())) {
                return Optional.empty();
            }
            ObstacleEvent e = events.toDomain(row, engine.params().diversityWindow(), clock.instant());
            EvidenceRecord record = engine.apply(e, Evidence.orderResolved());
            if (!events.update(row, e, 1, row.severity())) {
                return null;
            }
            events.insertEvidence(eventId, record, null);
            publisher.publishEvent(new EventUpdated(eventId, EventStatus.valueOf(row.status()), e.status(),
                    row.severity(), row.typeCode()));
            return Optional.of(new FusionOutcome(eventId, true, e.status(), engine.credibility(e),
                    row.recurrenceCount()));
        }));
    }

    /**
     * “还在吗？”反馈（FR-U06，§6.2.2）：确认 Δℓ = w_c · max(0, logit r_u)，否认 Δℓ = −w_d · max(0, logit r_u)；
     * 同一用户 24 小时内对同一事件的第 k 条证据按 γ^(k−1) 折扣（引擎负责）。
     *
     * <p>冷却检查放在重试的事务里：同一用户并发提交两次时，乐观锁让后提交的那次重试，重试时就能看到前一次的反馈。
     *
     * @param cooldown 同一用户对同一事件两次反馈的最小间隔
     * @throws BizException 事件不存在（NOT_FOUND）、已经结束或还在冷却中（IDEMPOTENCY_CONFLICT）
     */
    public FeedbackOutcome applyFeedback(long eventId, long userId, boolean stillThere, double reliability,
                                         Duration cooldown) {
        Evidence evidence = stillThere ? Evidence.confirm(userId, reliability) : Evidence.deny(userId, reliability);
        return withRetry(() -> tx.execute(status -> {
            EventRepository.EventRow row = events.findById(eventId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "事件不存在"));
            EventStatus before = EventStatus.valueOf(row.status());
            if (!before.isLive()) {
                throw new BizException(ErrorCode.IDEMPOTENCY_CONFLICT, "这处障碍已经" + endedText(before) + "，不用再反馈了");
            }
            Instant now = clock.instant();
            Optional<Instant> last = events.lastFeedbackAt(eventId, userId);
            if (last.isPresent() && last.get().isAfter(now.minus(cooldown))) {
                throw new BizException(ErrorCode.IDEMPOTENCY_CONFLICT,
                        "你刚反馈过这处障碍，" + cooldown.toMinutes() + " 分钟内不用重复反馈");
            }
            ObstacleEvent e = events.toDomain(row, engine.params().diversityWindow(), now);
            EvidenceRecord record = engine.apply(e, evidence);
            if (!events.update(row, e, 1, row.severity())) {
                return null;
            }
            events.insertEvidence(eventId, record, null);
            publisher.publishEvent(new EventUpdated(eventId, before, e.status(), row.severity(), row.typeCode()));
            return new FeedbackOutcome(eventId, before, record);
        }));
    }

    /**
     * 一条反馈融合后的结果。
     *
     * @param statusBefore 反馈前的状态
     * @param record       写进证据表的那条证据（含权重、Δℓ、反馈后的对数几率和状态）
     */
    public record FeedbackOutcome(long eventId, EventStatus statusBefore, EvidenceRecord record) {
    }

    private static String endedText(EventStatus s) {
        return switch (s) {
            case EXPIRED -> "失效";
            case REJECTED -> "被驳回";
            case RESOLVED -> "处置完成";
            default -> "结束";
        };
    }

    /** 一次尝试；遇到乐观锁冲突返回 null，由 {@link #withRetry} 重试。 */
    private FusionOutcome fuseOnce(long reportId, LngLat point, Double accuracyM, EventRepository.TypeInfo type,
                                   int severity, List<Evidence> evidence, Instant expectedEnd, Long mergeIntoEventId) {
        Instant now = clock.instant();
        double radius = Math.max(15, 2 * (accuracyM == null ? 0 : accuracyM));
        Optional<EventRepository.EventRow> candidate = mergeIntoEventId == null
                ? events.findLiveCandidate(point, radius, type.code(), type.category())
                : Optional.of(events.findById(mergeIntoEventId).filter(r -> isLive(r.status()))
                        .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID, "要合并的事件不存在或已经结束")));
        if (candidate.isPresent()) {
            EventRepository.EventRow row = candidate.get();
            ObstacleEvent e = events.toDomain(row, engine.params().diversityWindow(), now);
            List<EvidenceRecord> records = applyAll(e, evidence);
            applyExpectedEnd(e, expectedEnd);
            if (!events.update(row, e, records.size(), severity)) {
                return null;
            }
            for (EvidenceRecord record : records) {
                events.insertEvidence(row.id(), record, reportId);
            }
            publisher.publishEvent(new EventUpdated(row.id(), EventStatus.valueOf(row.status()), e.status(),
                    Math.max(row.severity(), severity), row.typeCode()));
            return new FusionOutcome(row.id(), true, e.status(), engine.credibility(e), row.recurrenceCount());
        }
        Optional<EventRepository.EventRow> previous =
                events.findRecentlyEnded(point, radius, type.code(), now.minus(RECURRENCE_WINDOW));
        ObstacleEvent e = engine.newEvent(type.params());
        List<EvidenceRecord> records = applyAll(e, evidence);
        applyExpectedEnd(e, expectedEnd);
        Long previousId = previous.map(EventRepository.EventRow::id).orElse(null);
        int recurrence = previous.map(p -> p.recurrenceCount() + 1).orElse(0);
        long id = events.insert(e, type.code(), severity, point, accuracyM, previousId, recurrence);
        for (EvidenceRecord record : records) {
            events.insertEvidence(id, record, reportId);
        }
        publisher.publishEvent(new EventUpdated(id, null, e.status(), severity, type.code()));
        return new FusionOutcome(id, false, e.status(), engine.credibility(e), recurrence);
    }

    private List<EvidenceRecord> applyAll(ObstacleEvent e, List<Evidence> evidence) {
        List<EvidenceRecord> records = new ArrayList<>(evidence.size());
        for (Evidence x : evidence) {
            records.add(engine.apply(e, x));
        }
        return records;
    }

    private <T> T withRetry(Supplier<T> attempt) {
        for (int i = 1; ; i++) {
            T result = attempt.get();
            if (result != null) {
                return result;
            }
            if (i >= MAX_ATTEMPTS) {
                throw new BizException(ErrorCode.SYSTEM_ERROR, "同一事件并发更新冲突，请稍后重试");
            }
        }
    }

    private EventRepository.TypeInfo requireType(String typeCode) {
        return events.findType(typeCode)
                .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID, "未知的障碍类型：" + typeCode));
    }

    private static boolean isLive(String status) {
        return EventStatus.valueOf(status).isLive();
    }

    private void applyExpectedEnd(ObstacleEvent e, Instant expectedEnd) {
        if (expectedEnd != null && e.status().isLive() && !e.type().isPermanent()) {
            engine.setExpectedEnd(e, expectedEnd);
        }
    }
}
