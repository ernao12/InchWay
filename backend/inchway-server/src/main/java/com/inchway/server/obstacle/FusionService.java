package com.inchway.server.obstacle;

import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.geo.LngLat;
import com.inchway.fusion.Evidence;
import com.inchway.fusion.EvidenceRecord;
import com.inchway.fusion.FusionEngine;
import com.inchway.fusion.ObstacleEvent;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 把一条提交的上报融合进事件（规划 §6.2）：先找可关联的活事件（§6.2.1），有就合并，没有就新建（并判断是否复发），
 * 然后交给 fusion-core 计算可信度和状态。并发冲突（乐观锁）时最多重试 3 次。
 */
@Service
public class FusionService {

    /** 复发窗口：90 天内同一位置失效或办结过的同类事件（§6.2.8）。 */
    static final Duration RECURRENCE_WINDOW = Duration.ofDays(90);

    private static final int MAX_ATTEMPTS = 3;

    private final EventRepository events;
    private final FusionEngine engine;
    private final TransactionTemplate tx;
    private final Clock clock;

    public FusionService(EventRepository events, FusionEngine engine, TransactionTemplate tx, Clock clock) {
        this.events = events;
        this.engine = engine;
        this.tx = tx;
        this.clock = clock;
    }

    /**
     * @param reportId    上报 ID，记进证据
     * @param userId      上报者
     * @param point       WGS-84 位置
     * @param accuracyM   定位精度（米），决定关联半径 max(15 m, 2σ)
     * @param typeCode    用户确认或修正后的类型
     * @param severity    用户确认或修正后的严重等级
     * @param aiProb      AI 判断“照片里有障碍”的概率；AI 失败时传 0.5（不加分也不减分）
     * @param reliability 上报者信誉 r_u
     * @param expectedEnd 预计结束时间（如施工期限）；只对会衰减的类型生效
     */
    public FusionOutcome fuseReport(long reportId, long userId, LngLat point, Double accuracyM, String typeCode,
                                    int severity, double aiProb, double reliability, Instant expectedEnd) {
        EventRepository.TypeInfo type = events.findType(typeCode)
                .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID, "未知的障碍类型：" + typeCode));
        double radius = Math.max(15, 2 * (accuracyM == null ? 0 : accuracyM));
        Evidence evidence = Evidence.report(userId, reliability, aiProb);
        for (int attempt = 1; ; attempt++) {
            FusionOutcome outcome = tx.execute(status ->
                    fuseOnce(reportId, point, accuracyM, type, severity, radius, evidence, expectedEnd));
            if (outcome != null) {
                return outcome;
            }
            if (attempt >= MAX_ATTEMPTS) {
                throw new BizException(ErrorCode.SYSTEM_ERROR, "同一事件并发更新冲突，请稍后重试");
            }
        }
    }

    /** 一次尝试；遇到乐观锁冲突返回 null。 */
    private FusionOutcome fuseOnce(long reportId, LngLat point, Double accuracyM, EventRepository.TypeInfo type,
                                   int severity, double radius, Evidence evidence, Instant expectedEnd) {
        Instant now = clock.instant();
        Optional<EventRepository.EventRow> candidate =
                events.findLiveCandidate(point, radius, type.code(), type.category());
        if (candidate.isPresent()) {
            EventRepository.EventRow row = candidate.get();
            ObstacleEvent e = events.toDomain(row, engine.params().diversityWindow(), now);
            EvidenceRecord record = engine.apply(e, evidence);
            applyExpectedEnd(e, expectedEnd);
            if (!events.update(row, e, 1, severity)) {
                return null;
            }
            events.insertEvidence(row.id(), record, reportId);
            return new FusionOutcome(row.id(), true, e.status(), engine.credibility(e), row.recurrenceCount());
        }
        Optional<EventRepository.EventRow> previous =
                events.findRecentlyEnded(point, radius, type.code(), now.minus(RECURRENCE_WINDOW));
        ObstacleEvent e = engine.newEvent(type.params());
        EvidenceRecord record = engine.apply(e, evidence);
        applyExpectedEnd(e, expectedEnd);
        Long previousId = previous.map(EventRepository.EventRow::id).orElse(null);
        int recurrence = previous.map(p -> p.recurrenceCount() + 1).orElse(0);
        long id = events.insert(e, type.code(), severity, point, accuracyM, previousId, recurrence);
        events.insertEvidence(id, record, reportId);
        return new FusionOutcome(id, false, e.status(), engine.credibility(e), recurrence);
    }

    private void applyExpectedEnd(ObstacleEvent e, Instant expectedEnd) {
        if (expectedEnd != null && e.status().isLive() && !e.type().isPermanent()) {
            engine.setExpectedEnd(e, expectedEnd);
        }
    }
}
