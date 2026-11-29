package com.inchway.server.obstacle;

import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.geo.CoordTransformer;
import com.inchway.common.geo.Crs;
import com.inchway.common.geo.LngLat;
import com.inchway.fusion.EventStatus;
import com.inchway.fusion.FusionEngine;
import com.inchway.fusion.FusionParams;
import com.inchway.fusion.LogOdds;
import com.inchway.fusion.ObstacleEvent;
import com.inchway.fusion.TypeParams;
import com.inchway.server.system.ObstacleTypeRepository;
import com.inchway.server.system.ObstacleTypeView;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * 事件可信度时间线（FR-W04）：把证据链还原成 P(t) 曲线。
 *
 * <p>每段曲线从一条证据处理后的状态 (ℓ_k, t_k) 出发，用 {@link FusionEngine#logOddsAt} 衰减到下一条证据，
 * 和融合引擎、数据库函数 fn_credibility 用的是同一个公式。状态检查（定时任务）只改状态、不改衰减过程，
 * 所以两条证据之间不用单独处理；事件被定时任务判为失效后曲线就停在那一刻的值。
 * 简化：预计结束时间按事件当前的值处理（中途才填写的施工期限会影响它之前那几段的画法）。
 */
@Service
public class EventTimelineService {

    /** 每段曲线的采样点数（两条证据之间、最后一条证据到现在）。 */
    static final int SAMPLES_PER_SEGMENT = 48;

    private final EventRepository events;
    private final ObstacleTypeRepository types;
    private final FusionEngine engine;
    private final FusionParams params;
    private final Clock clock;

    public EventTimelineService(EventRepository events, ObstacleTypeRepository types, FusionEngine engine,
                                FusionParams params, Clock clock) {
        this.events = events;
        this.types = types;
        this.engine = engine;
        this.params = params;
        this.clock = clock;
    }

    public EventTimelineView timeline(long eventId, Crs crs) {
        EventRepository.EventRow row = events.findById(eventId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "事件不存在"));
        List<EventRepository.EvidenceRow> evidence = events.findEvidence(eventId);
        Instant now = clock.instant();
        TypeParams type = row.typeParams();
        EventStatus status = EventStatus.valueOf(row.status());
        ObstacleEvent current = segment(type, status, row.logOdds(), row.logOddsAt(), row);
        double credibility = LogOdds.sigmoid(engine.logOddsAt(current, now));

        LngLat p = CoordTransformer.fromWgs84(new LngLat(row.lng(), row.lat()), crs);
        String typeName = types.findAll().stream().filter(t -> t.code().equals(row.typeCode()))
                .map(ObstacleTypeView::name).findFirst().orElse(row.typeCode());
        var event = new EventTimelineView.TimelineEvent(row.id(), row.typeCode(), typeName, row.category(),
                row.severity(), row.status(), credibility, p.lng(), p.lat(), crs.name(), evidence.size(),
                row.reporterCount(), row.recurrenceCount(), odt(row.firstSeenAt()), odt(row.lastEvidenceAt()),
                odt(row.expectedEndAt()), status.isLive() ? odt(row.nextTransitionAt()) : null,
                type.halfLife() == null ? null : type.halfLife().toSeconds() / 3600.0, type.prior());
        var thresholds = new EventTimelineView.TimelineThresholds(params.thetaOn(), params.thetaKeep(),
                params.thetaOff());
        List<EventTimelineView.TimelineEvidence> evidenceViews = evidence.stream().map(EventTimelineService::view).toList();
        return new EventTimelineView(event, thresholds, curve(row, status, evidence, now), evidenceViews, odt(now));
    }

    private List<EventTimelineView.CurvePoint> curve(EventRepository.EventRow row, EventStatus status,
                                                     List<EventRepository.EvidenceRow> evidence, Instant now) {
        List<EventTimelineView.CurvePoint> points = new ArrayList<>();
        if (evidence.isEmpty()) {
            points.add(point(row.firstSeenAt(), LogOdds.sigmoid(row.logOdds())));
            return points;
        }
        boolean live = status.isLive();
        EventRepository.EvidenceRow last = evidence.get(evidence.size() - 1);
        // 活事件画到现在；已结束的画到结束那一刻（最后一条证据，或定时任务判为失效的时刻）
        Instant end = live ? now : max(row.logOddsAt(), last.createdAt());
        for (int i = 0; i < evidence.size(); i++) {
            EventRepository.EvidenceRow ev = evidence.get(i);
            Instant t0 = ev.createdAt();
            points.add(point(t0, LogOdds.sigmoid(ev.logOddsAfter() - ev.deltaLogOdds())));
            points.add(point(t0, LogOdds.sigmoid(ev.logOddsAfter())));
            boolean lastSegment = i == evidence.size() - 1;
            Instant t1 = lastSegment ? end : evidence.get(i + 1).createdAt();
            if (!t1.isAfter(t0)) {
                continue;
            }
            ObstacleEvent seg = segment(row.typeParams(), ev.statusAfter(), ev.logOddsAfter(), t0, row);
            for (int k = 1; k <= SAMPLES_PER_SEGMENT; k++) {
                Instant t = t0.plus(Duration.between(t0, t1).multipliedBy(k).dividedBy(SAMPLES_PER_SEGMENT));
                points.add(point(t, LogOdds.sigmoid(engine.logOddsAt(seg, t))));
            }
        }
        return points;
    }

    /** 从某个时刻的状态出发的“一段”：只用于按时间求衰减后的对数几率。 */
    private static ObstacleEvent segment(TypeParams type, EventStatus status, double logOdds, Instant at,
                                         EventRepository.EventRow row) {
        return ObstacleEvent.restore(type, status, logOdds, at, row.firstSeenAt(), at, null, row.expectedEndAt(),
                List.of(), Set.of());
    }

    private static EventTimelineView.TimelineEvidence view(EventRepository.EvidenceRow ev) {
        boolean fromUser = ev.kind().fromUser();
        return new EventTimelineView.TimelineEvidence(ev.id(), ev.kind().name(), odt(ev.createdAt()),
                ev.deltaLogOdds(), LogOdds.sigmoid(ev.logOddsAfter() - ev.deltaLogOdds()),
                LogOdds.sigmoid(ev.logOddsAfter()), ev.statusAfter().name(), fromUser ? ev.reliability() : null,
                ev.aiProb(), ev.weight(), ev.reportId(), fromUser ? ev.userName() : null);
    }

    private static EventTimelineView.CurvePoint point(Instant t, double p) {
        return new EventTimelineView.CurvePoint(odt(t), p);
    }

    private static Instant max(Instant a, Instant b) {
        return a.isAfter(b) ? a : b;
    }

    private static OffsetDateTime odt(Instant i) {
        return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
