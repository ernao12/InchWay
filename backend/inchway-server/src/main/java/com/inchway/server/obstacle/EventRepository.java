package com.inchway.server.obstacle;

import com.inchway.common.geo.LngLat;
import com.inchway.fusion.EventStatus;
import com.inchway.fusion.EvidenceKind;
import com.inchway.fusion.EvidenceRecord;
import com.inchway.fusion.ObstacleEvent;
import com.inchway.fusion.TypeParams;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** obstacle_event / obstacle_evidence 的读写。空间条件手写在 SQL 里（规划 §4.2），坐标一律 WGS-84。 */
@Repository
public class EventRepository {

    private static final String EVENT_COLUMNS = """
            e.id, e.type_code, t.category, e.severity, e.status, ST_X(e.geom) AS lng, ST_Y(e.geom) AS lat,
            e.log_odds, e.log_odds_at, e.next_transition_at, e.expected_end_at, e.first_seen_at, e.last_evidence_at,
            e.evidence_count, e.reporter_count, e.previous_event_id, e.recurrence_count, e.version,
            t.half_life_hours, t.prior
            """;

    private static final String POINT = "ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)";

    private final JdbcClient jdbc;

    public EventRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 一行事件及其类型参数。 */
    public record EventRow(long id, String typeCode, String category, int severity, String status, double lng, double lat,
                           double logOdds, Instant logOddsAt, Instant nextTransitionAt, Instant expectedEndAt,
                           Instant firstSeenAt, Instant lastEvidenceAt, int evidenceCount, int reporterCount,
                           Long previousEventId, int recurrenceCount, int version, TypeParams typeParams) {
    }

    /** 关联候选（§6.2.1）：半径内、同大类、活着的事件，按“归一化距离 + 类型不一致惩罚”取代价最小的一个。 */
    public Optional<EventRow> findLiveCandidate(LngLat p, double radiusM, String typeCode, String category) {
        return jdbc.sql("SELECT " + EVENT_COLUMNS + """
                        FROM obstacle_event e JOIN obstacle_type t ON t.code = e.type_code
                        WHERE e.status IN ('PENDING', 'ACTIVE') AND t.category = :category
                          AND ST_DWithin(e.geom::geography, %s::geography, :radius)
                        ORDER BY ST_Distance(e.geom::geography, %s::geography) / :radius
                                 + CASE WHEN e.type_code = :code THEN 0 ELSE 0.5 END
                        LIMIT 1
                        """.formatted(POINT, POINT))
                .param("lng", p.lng()).param("lat", p.lat()).param("radius", radiusM)
                .param("code", typeCode).param("category", category)
                .query(EventRepository::mapEvent).optional();
    }

    /** 复发判断：半径内 90 天内失效或办结的同类事件（以最近一次更新时刻近似结束时刻）。 */
    public Optional<EventRow> findRecentlyEnded(LngLat p, double radiusM, String typeCode, Instant since) {
        return jdbc.sql("SELECT " + EVENT_COLUMNS + """
                        FROM obstacle_event e JOIN obstacle_type t ON t.code = e.type_code
                        WHERE e.status IN ('EXPIRED', 'RESOLVED') AND e.type_code = :code AND e.log_odds_at >= :since
                          AND ST_DWithin(e.geom::geography, %s::geography, :radius)
                        ORDER BY e.log_odds_at DESC
                        LIMIT 1
                        """.formatted(POINT))
                .param("lng", p.lng()).param("lat", p.lat()).param("radius", radiusM)
                .param("code", typeCode).param("since", odt(since))
                .query(EventRepository::mapEvent).optional();
    }

    public Optional<EventRow> findById(long id) {
        return jdbc.sql("SELECT " + EVENT_COLUMNS
                        + " FROM obstacle_event e JOIN obstacle_type t ON t.code = e.type_code WHERE e.id = :id")
                .param("id", id).query(EventRepository::mapEvent).optional();
    }

    /** 到了跃迁检查时刻的活着的事件（走 idx_event_transition 部分索引）。 */
    public List<EventRow> findDueForTransition(Instant now, int limit) {
        return jdbc.sql("SELECT " + EVENT_COLUMNS + """
                        FROM obstacle_event e JOIN obstacle_type t ON t.code = e.type_code
                        WHERE e.status IN ('PENDING', 'ACTIVE') AND e.next_transition_at <= :now
                        ORDER BY e.next_transition_at
                        LIMIT :limit
                        """)
                .param("now", odt(now)).param("limit", limit)
                .query(EventRepository::mapEvent).list();
    }

    public long insert(ObstacleEvent e, String typeCode, int severity, LngLat p, Double posSigmaM,
                       Long previousEventId, int recurrenceCount) {
        return jdbc.sql("""
                        INSERT INTO obstacle_event (type_code, severity, status, geom, pos_sigma_m, log_odds, log_odds_at,
                            next_transition_at, evidence_count, reporter_count, previous_event_id, recurrence_count,
                            expected_end_at, first_seen_at, last_evidence_at)
                        VALUES (:code, :severity, :status, %s, :sigma, :logOdds, :logOddsAt, :next, :evidenceCount,
                            :reporterCount, :previous, :recurrence, :expectedEnd, :firstSeen, :lastEvidence)
                        RETURNING id
                        """.formatted(POINT))
                .param("code", typeCode).param("severity", severity).param("status", e.status().name())
                .param("lng", p.lng()).param("lat", p.lat()).param("sigma", posSigmaM)
                .param("logOdds", e.logOdds()).param("logOddsAt", odt(e.logOddsAt()))
                .param("next", odt(e.nextTransitionAt())).param("evidenceCount", e.evidenceCount())
                .param("reporterCount", e.reporterCount()).param("previous", previousEventId)
                .param("recurrence", recurrenceCount).param("expectedEnd", odt(e.expectedEndAt()))
                .param("firstSeen", odt(e.firstSeenAt())).param("lastEvidence", odt(e.lastEvidenceAt()))
                .query(Long.class).single();
    }

    /** 乐观锁更新（obstacle_event.version）；返回 false 表示并发冲突，调用方重试。 */
    public boolean update(EventRow row, ObstacleEvent e, int addedEvidence, int severity) {
        int n = jdbc.sql("""
                        UPDATE obstacle_event SET status = :status, log_odds = :logOdds, log_odds_at = :logOddsAt,
                            next_transition_at = :next, expected_end_at = :expectedEnd,
                            evidence_count = evidence_count + :added, reporter_count = :reporterCount,
                            last_evidence_at = :lastEvidence, severity = GREATEST(severity, :severity),
                            version = version + 1
                        WHERE id = :id AND version = :version
                        """)
                .param("status", e.status().name()).param("logOdds", e.logOdds())
                .param("logOddsAt", odt(e.logOddsAt())).param("next", odt(e.nextTransitionAt()))
                .param("expectedEnd", odt(e.expectedEndAt())).param("added", addedEvidence)
                .param("reporterCount", e.reporterCount()).param("lastEvidence", odt(e.lastEvidenceAt()))
                .param("severity", severity).param("id", row.id()).param("version", row.version())
                .update();
        return n == 1;
    }

    /** 复核改类、改严重度：直接设定（不取较大值），乐观锁版本号加一。调用方随后重新读取事件。 */
    public void updateTypeAndSeverity(long id, String typeCode, int severity) {
        jdbc.sql("UPDATE obstacle_event SET type_code = :code, severity = :severity, version = version + 1 WHERE id = :id")
                .param("code", typeCode).param("severity", severity).param("id", id)
                .update();
    }

    public void insertEvidence(long eventId, EvidenceRecord r, Long reportId) {
        jdbc.sql("""
                        INSERT INTO obstacle_evidence (event_id, kind, user_id, report_id, reliability, ai_prob, weight,
                            delta_log_odds, log_odds_after, status_after, created_at)
                        VALUES (:eventId, :kind, :userId, :reportId, :reliability, :aiProb, :weight, :delta, :after,
                            :statusAfter, :createdAt)
                        """)
                .param("eventId", eventId).param("kind", r.kind().name()).param("userId", r.userId())
                .param("reportId", reportId).param("reliability", r.reliability()).param("aiProb", r.aiProb())
                .param("weight", r.weight()).param("delta", r.deltaLogOdds()).param("after", r.logOddsAfter())
                .param("statusAfter", r.statusAfter().name()).param("createdAt", odt(r.createdAt()))
                .update();
    }

    /** 这个用户最近一次对这个事件说“还在”或“没了”的时间（反馈冷却）。 */
    public Optional<Instant> lastFeedbackAt(long eventId, long userId) {
        return jdbc.sql("""
                        SELECT created_at FROM obstacle_evidence
                        WHERE event_id = :id AND user_id = :userId AND kind IN ('CONFIRM', 'DENY')
                        ORDER BY created_at DESC, id DESC
                        LIMIT 1
                        """)
                .param("id", eventId).param("userId", userId)
                .query((rs, i) -> instant(rs, "created_at"))
                .optional();
    }

    /** 某点到事件的球面距离（米）；事件不存在时为 empty。 */
    public Optional<Double> distanceM(long eventId, LngLat p) {
        return jdbc.sql("SELECT ST_Distance(geom::geography, " + POINT + "::geography) FROM obstacle_event WHERE id = :id")
                .param("lng", p.lng()).param("lat", p.lat()).param("id", eventId)
                .query(Double.class)
                .optional();
    }

    /** 时间线用的一条证据（含上报人显示名）。 */
    public record EvidenceRow(long id, EvidenceKind kind, Long userId, Long reportId, double reliability, Double aiProb,
                              double weight, double deltaLogOdds, double logOddsAfter, EventStatus statusAfter,
                              Instant createdAt, String userName) {
    }

    /** 事件的全部证据，按时间排序（可信度时间线，FR-W04）。 */
    public List<EvidenceRow> findEvidence(long eventId) {
        return jdbc.sql("""
                        SELECT v.id, v.kind, v.user_id, v.report_id, v.reliability, v.ai_prob, v.weight,
                               v.delta_log_odds, v.log_odds_after, v.status_after, v.created_at, u.display_name
                        FROM obstacle_evidence v LEFT JOIN sys_user u ON u.id = v.user_id
                        WHERE v.event_id = :id
                        ORDER BY v.created_at, v.id
                        """)
                .param("id", eventId)
                .query((rs, i) -> new EvidenceRow(rs.getLong("id"), EvidenceKind.valueOf(rs.getString("kind")),
                        rs.getObject("user_id", Long.class), rs.getObject("report_id", Long.class),
                        rs.getDouble("reliability"), rs.getObject("ai_prob", Double.class), rs.getDouble("weight"),
                        rs.getDouble("delta_log_odds"), rs.getDouble("log_odds_after"),
                        EventStatus.valueOf(rs.getString("status_after")), instant(rs, "created_at"),
                        rs.getString("display_name")))
                .list();
    }

    /** 重建领域对象：多样性折扣需要窗口内的证据，独立上报人数需要全部上报人。 */
    public ObstacleEvent toDomain(EventRow row, Duration diversityWindow, Instant now) {
        List<EvidenceRecord> recent = jdbc.sql("""
                        SELECT kind, user_id, reliability, ai_prob, weight, delta_log_odds, log_odds_after, status_after,
                               created_at
                        FROM obstacle_evidence WHERE event_id = :id AND created_at > :since ORDER BY created_at, id
                        """)
                .param("id", row.id()).param("since", odt(now.minus(diversityWindow)))
                .query((rs, i) -> new EvidenceRecord(
                        EvidenceKind.valueOf(rs.getString("kind")),
                        rs.getObject("user_id", Long.class),
                        rs.getDouble("reliability"),
                        rs.getObject("ai_prob", Double.class),
                        rs.getDouble("weight"),
                        rs.getDouble("delta_log_odds"),
                        rs.getDouble("log_odds_after"),
                        EventStatus.valueOf(rs.getString("status_after")),
                        instant(rs, "created_at")))
                .list();
        Set<Long> reporters = new HashSet<>(jdbc.sql("""
                        SELECT DISTINCT user_id FROM obstacle_evidence
                        WHERE event_id = :id AND kind = 'REPORT' AND user_id IS NOT NULL
                        """)
                .param("id", row.id()).query(Long.class).list());
        return ObstacleEvent.restore(row.typeParams(), EventStatus.valueOf(row.status()), row.logOdds(),
                row.logOddsAt(), row.firstSeenAt(), row.lastEvidenceAt(), row.nextTransitionAt(),
                row.expectedEndAt(), recent, reporters);
    }

    public Optional<TypeInfo> findType(String code) {
        return jdbc.sql("SELECT code, category, default_severity, half_life_hours, prior FROM obstacle_type WHERE code = :code")
                .param("code", code)
                .query((rs, i) -> new TypeInfo(rs.getString("code"), rs.getString("category"),
                        rs.getInt("default_severity"), typeParams(rs, "code")))
                .optional();
    }

    /** 类型的融合参数和大类。 */
    public record TypeInfo(String code, String category, int defaultSeverity, TypeParams params) {
    }

    private static EventRow mapEvent(ResultSet rs, int rowNum) throws SQLException {
        return new EventRow(rs.getLong("id"), rs.getString("type_code"), rs.getString("category"),
                rs.getInt("severity"), rs.getString("status"), rs.getDouble("lng"), rs.getDouble("lat"),
                rs.getDouble("log_odds"), instant(rs, "log_odds_at"), instant(rs, "next_transition_at"),
                instant(rs, "expected_end_at"), instant(rs, "first_seen_at"), instant(rs, "last_evidence_at"),
                rs.getInt("evidence_count"), rs.getInt("reporter_count"), rs.getObject("previous_event_id", Long.class),
                rs.getInt("recurrence_count"), rs.getInt("version"), typeParams(rs, "type_code"));
    }

    private static TypeParams typeParams(ResultSet rs, String codeColumn) throws SQLException {
        Double hours = rs.getObject("half_life_hours", Double.class);
        Duration halfLife = hours == null ? null : Duration.ofSeconds(Math.round(hours * 3600));
        return new TypeParams(rs.getString(codeColumn), halfLife, rs.getDouble("prior"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    static OffsetDateTime odt(Instant i) {
        return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
