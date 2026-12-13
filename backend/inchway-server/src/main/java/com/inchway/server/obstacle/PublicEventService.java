package com.inchway.server.obstacle;

import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.geo.CoordTransformer;
import com.inchway.common.geo.Crs;
import com.inchway.common.geo.LngLat;
import com.inchway.fusion.EventStatus;
import com.inchway.fusion.EvidenceRecord;
import com.inchway.fusion.FusionParams;
import com.inchway.fusion.LogOdds;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * 公众端的事件详情和“还在吗？”反馈（FR-U05、FR-U06）。
 *
 * <p>反馈规则：只能对活着的（生效或待确认）事件反馈；反馈人要在事件 200 米以内，
 * 位置只用来核对距离、不存库；同一用户对同一事件 10 分钟内只能反馈一次，超过 10 分钟的重复反馈照常记录，
 * 由融合引擎按多样性折扣降权（§6.2.2）。
 */
@Service
public class PublicEventService {

    /** 反馈人离事件的最远距离（米）：手机定位在楼宇间可能偏几十米，留足余量；主要挡住不在现场的批量否认。 */
    static final double FEEDBACK_RADIUS_M = 200;

    /** 同一用户对同一事件两次反馈的最小间隔：防连点、防刷量。 */
    static final Duration FEEDBACK_COOLDOWN = Duration.ofMinutes(10);

    private final JdbcClient jdbc;
    private final EventRepository events;
    private final FusionService fusion;
    private final ReputationRepository reputations;
    private final FusionParams params;
    private final Clock clock;

    public PublicEventService(JdbcClient jdbc, EventRepository events, FusionService fusion,
                              ReputationRepository reputations, FusionParams params, Clock clock) {
        this.jdbc = jdbc;
        this.events = events;
        this.fusion = fusion;
        this.reputations = reputations;
        this.params = params;
        this.clock = clock;
    }

    /** 事件详情；可信度用数据库函数 fn_credibility 按当前时刻现算，与附近查询、融合引擎一致。 */
    public EventDetailView detail(long eventId, long userId, Crs crs) {
        Instant now = clock.instant();
        DetailRow row = jdbc.sql("""
                        SELECT e.id, e.type_code, t.name, t.category, e.severity, e.status,
                               fn_credibility(e.log_odds, e.log_odds_at, e.status, t.prior, t.half_life_hours,
                                              e.expected_end_at, :now, :hlEnd) AS credibility,
                               ST_X(e.geom) AS lng, ST_Y(e.geom) AS lat, e.reporter_count, e.recurrence_count,
                               e.first_seen_at, e.last_evidence_at, e.expected_end_at,
                               (SELECT count(*) FROM obstacle_evidence v WHERE v.event_id = e.id AND v.kind = 'CONFIRM')
                                   AS confirms,
                               (SELECT count(*) FROM obstacle_evidence v WHERE v.event_id = e.id AND v.kind = 'DENY')
                                   AS denies
                        FROM obstacle_event e JOIN obstacle_type t ON t.code = e.type_code
                        WHERE e.id = :id
                        """)
                .param("now", odt(now))
                .param("hlEnd", params.halfLifeAfterEnd().toSeconds() / 3600.0)
                .param("id", eventId)
                .query((rs, i) -> new DetailRow(rs.getLong("id"), rs.getString("type_code"), rs.getString("name"),
                        rs.getString("category"), rs.getInt("severity"), EventStatus.valueOf(rs.getString("status")),
                        rs.getDouble("credibility"), rs.getDouble("lng"), rs.getDouble("lat"),
                        rs.getInt("reporter_count"), rs.getInt("recurrence_count"),
                        rs.getObject("first_seen_at", OffsetDateTime.class),
                        rs.getObject("last_evidence_at", OffsetDateTime.class),
                        rs.getObject("expected_end_at", OffsetDateTime.class),
                        rs.getInt("confirms"), rs.getInt("denies")))
                .optional()
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "事件不存在"));
        EventDetailView.MyFeedback mine = jdbc.sql("""
                        SELECT kind, created_at FROM obstacle_evidence
                        WHERE event_id = :id AND user_id = :userId AND kind IN ('CONFIRM', 'DENY')
                        ORDER BY created_at DESC, id DESC
                        LIMIT 1
                        """)
                .param("id", eventId).param("userId", userId)
                .query((rs, i) -> new EventDetailView.MyFeedback("CONFIRM".equals(rs.getString("kind")),
                        rs.getObject("created_at", OffsetDateTime.class)))
                .optional()
                .orElse(null);
        OffsetDateTime next = null;
        if (mine != null && row.status().isLive()) {
            Instant allowed = mine.at().toInstant().plus(FEEDBACK_COOLDOWN);
            next = allowed.isAfter(now) ? odt(allowed) : null;
        }
        LngLat p = CoordTransformer.fromWgs84(new LngLat(row.lng(), row.lat()), crs);
        return new EventDetailView(row.id(), row.typeCode(), row.typeName(), row.category(), row.severity(),
                row.status(), row.credibility(), p.lng(), p.lat(), crs.name(), row.reporterCount(), row.confirms(),
                row.denies(), row.recurrenceCount(), row.firstSeenAt(), row.lastEvidenceAt(), row.expectedEndAt(),
                mine, next, FEEDBACK_RADIUS_M);
    }

    /** 提交“还在”或“没了”：核对距离 → 取当前信誉 → 融合（冷却和事件状态在融合的事务里检查）。 */
    public FeedbackResult feedback(long eventId, long userId, FeedbackRequest request) {
        LngLat p = CoordTransformer.toWgs84(new LngLat(request.lng(), request.lat()), Crs.parse(request.crs()));
        double d = events.distanceM(eventId, p)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "事件不存在"));
        if (d > FEEDBACK_RADIUS_M) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "你离这处障碍约 " + distanceText(d) + "，走到 " + Math.round(FEEDBACK_RADIUS_M) + " 米以内再反馈");
        }
        double reliability = reputations.find(userId, clock.instant()).reliability();
        FusionService.FeedbackOutcome o = fusion.applyFeedback(eventId, userId, request.stillThere(), reliability,
                FEEDBACK_COOLDOWN);
        EvidenceRecord r = o.record();
        return new FeedbackResult(eventId, request.stillThere(), r.weight(), r.deltaLogOdds(),
                LogOdds.sigmoid(r.logOddsAfter() - r.deltaLogOdds()), LogOdds.sigmoid(r.logOddsAfter()),
                o.statusBefore(), r.statusAfter(), d);
    }

    static String distanceText(double meters) {
        return meters >= 1000 ? String.format(Locale.ROOT, "%.1f 公里", meters / 1000) : Math.round(meters) + " 米";
    }

    private static OffsetDateTime odt(Instant i) {
        return OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private record DetailRow(long id, String typeCode, String typeName, String category, int severity,
                             EventStatus status, double credibility, double lng, double lat, int reporterCount,
                             int recurrenceCount, OffsetDateTime firstSeenAt, OffsetDateTime lastEvidenceAt,
                             OffsetDateTime expectedEndAt, int confirms, int denies) {
    }
}
