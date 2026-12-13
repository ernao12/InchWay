package com.inchway.server.report;

import com.inchway.common.geo.LngLat;
import com.inchway.server.media.StoredMedia;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** obstacle_report / report_media 的读写（坐标为 WGS-84）。 */
@Repository
public class ReportRepository {

    private static final String SELECT = """
            SELECT r.id, r.user_id, r.status, ST_X(r.geom) AS lng, ST_Y(r.geom) AS lat, r.accuracy_m, r.heading_deg,
                   r.ai_result::text AS ai_result, r.ai_model, r.ai_prob, r.user_type_code, r.user_severity,
                   r.reported_end_at, r.event_id, r.created_at, m.object_key_raw AS media_key,
                   m.object_key_public AS media_public_key, m.phash, r.loc_source, r.ai_done_at, r.submitted_at
            FROM obstacle_report r
            LEFT JOIN LATERAL (
                SELECT object_key_raw, object_key_public, phash FROM report_media WHERE report_id = r.id ORDER BY id LIMIT 1
            ) m ON TRUE
            """;

    private final JdbcClient jdbc;

    public ReportRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 一行上报。 */
    public record ReportRow(long id, long userId, String status, double lng, double lat, Double accuracyM,
                            Double headingDeg, String aiResult, String aiModel, Double aiProb, String userTypeCode,
                            Integer userSeverity, LocalDate reportedEndAt, Long eventId, OffsetDateTime createdAt,
                            String mediaKey, String mediaPublicKey, Long phash, String locSource,
                            OffsetDateTime aiDoneAt, OffsetDateTime submittedAt) {
    }

    public long insertDraft(long userId, LngLat p, Double accuracyM, Double headingDeg, String idempotencyKey,
                            OffsetDateTime now) {
        return jdbc.sql("""
                        INSERT INTO obstacle_report (user_id, status, geom, accuracy_m, heading_deg, loc_source,
                            idempotency_key, created_at)
                        VALUES (:userId, 'AI_PENDING', ST_SetSRID(ST_MakePoint(:lng, :lat), 4326), :accuracy, :heading,
                            'GNSS', :key, :now)
                        RETURNING id
                        """)
                .param("userId", userId).param("lng", p.lng()).param("lat", p.lat())
                .param("accuracy", accuracyM).param("heading", headingDeg).param("key", idempotencyKey)
                .param("now", now)
                .query(Long.class).single();
    }

    /**
     * 地图校正（FR-U03）：换成用户在地图上点的位置，来源记为 MANUAL，精度记为点选的误差。
     * 只改还没提交的上报，返回是否改到了（并发重复提交时为 false）。
     */
    public boolean correctLocation(long id, LngLat p, double accuracyM) {
        return jdbc.sql("""
                        UPDATE obstacle_report SET geom = ST_SetSRID(ST_MakePoint(:lng, :lat), 4326), accuracy_m = :accuracy,
                            loc_source = 'MANUAL'
                        WHERE id = :id AND status IN ('AI_DONE', 'AI_FAILED')
                        """)
                .param("lng", p.lng()).param("lat", p.lat()).param("accuracy", accuracyM).param("id", id)
                .update() == 1;
    }

    /** 上报现在的位置到某点的球面距离（米），和附近查询一样用 PostGIS 的 geography 算。 */
    public double distanceM(long id, LngLat p) {
        return jdbc.sql("""
                        SELECT ST_Distance(geom::geography, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography)
                        FROM obstacle_report WHERE id = :id
                        """)
                .param("lng", p.lng()).param("lat", p.lat()).param("id", id)
                .query(Double.class).single();
    }

    public void insertMedia(long reportId, StoredMedia m, OffsetDateTime now) {
        jdbc.sql("""
                        INSERT INTO report_media (report_id, object_key_raw, width, height, created_at)
                        VALUES (:reportId, :key, :width, :height, :now)
                        """)
                .param("reportId", reportId).param("key", m.key()).param("width", m.width())
                .param("height", m.height()).param("now", now)
                .update();
    }

    public Optional<ReportRow> findById(long id) {
        return jdbc.sql(SELECT + " WHERE r.id = :id").param("id", id).query(ReportRepository::map).optional();
    }

    public Optional<ReportRow> findByIdempotencyKey(String key) {
        return jdbc.sql(SELECT + " WHERE r.idempotency_key = :key").param("key", key)
                .query(ReportRepository::map).optional();
    }

    public List<ReportRow> findByUser(long userId, int limit, long offset) {
        return jdbc.sql(SELECT + " WHERE r.user_id = :userId ORDER BY r.created_at DESC, r.id DESC LIMIT :limit OFFSET :offset")
                .param("userId", userId).param("limit", limit).param("offset", offset)
                .query(ReportRepository::map).list();
    }

    public long countByUser(long userId) {
        return jdbc.sql("SELECT count(*) FROM obstacle_report WHERE user_id = :userId")
                .param("userId", userId).query(Long.class).single();
    }

    /** 停在 AI_PENDING 的草稿，按 ID 先后（后端启动时用来接着识别）。 */
    public List<Long> findAiPendingIds() {
        return jdbc.sql("SELECT id FROM obstacle_report WHERE status = 'AI_PENDING' ORDER BY id")
                .query(Long.class).list();
    }

    public void markAiDone(long id, String resultJson, String model, String promptVersion, double aiProb,
                           OffsetDateTime at) {
        jdbc.sql("""
                        UPDATE obstacle_report SET status = 'AI_DONE', ai_result = CAST(:result AS jsonb),
                            ai_model = :model, ai_prompt_ver = :ver, ai_prob = :prob, ai_done_at = :at
                        WHERE id = :id AND status = 'AI_PENDING'
                        """)
                .param("result", resultJson).param("model", model).param("ver", promptVersion)
                .param("prob", aiProb).param("at", at).param("id", id)
                .update();
    }

    public void markAiFailed(long id, String resultJson, OffsetDateTime at) {
        jdbc.sql("""
                        UPDATE obstacle_report SET status = 'AI_FAILED', ai_result = CAST(:result AS jsonb), ai_done_at = :at
                        WHERE id = :id AND status = 'AI_PENDING'
                        """)
                .param("result", resultJson).param("at", at).param("id", id)
                .update();
    }

    /** 记下打码图键和 pHash（Python AI 服务顺带产出）；传 null 的项保持原值。 */
    public void updateMediaArtifacts(long reportId, String publicKey, Long phash) {
        jdbc.sql("""
                        UPDATE report_media
                        SET object_key_public = COALESCE(CAST(:publicKey AS varchar), object_key_public),
                            phash = COALESCE(CAST(:phash AS bigint), phash)
                        WHERE id = (SELECT id FROM report_media WHERE report_id = :reportId ORDER BY id LIMIT 1)
                        """)
                .param("publicKey", publicKey).param("phash", phash).param("reportId", reportId)
                .update();
    }

    /** AI 识别失败的草稿提交后进复核队列，审核通过前不融合（规划 v1.14）；返回 false 表示状态已变。 */
    public boolean markInReview(long id, String typeCode, int severity, LocalDate endDate, OffsetDateTime at) {
        return jdbc.sql("""
                        UPDATE obstacle_report SET status = 'IN_REVIEW', user_type_code = :code, user_severity = :severity,
                            reported_end_at = :endDate, submitted_at = :at
                        WHERE id = :id AND status = 'AI_FAILED'
                        """)
                .param("code", typeCode).param("severity", severity).param("endDate", endDate).param("at", at)
                .param("id", id)
                .update() == 1;
    }

    /** 复核通过：等待复核的上报融合进了事件。 */
    public boolean markReviewedIntoEvent(long id, boolean merged, long eventId) {
        return jdbc.sql("""
                        UPDATE obstacle_report SET status = :status, event_id = :eventId
                        WHERE id = :id AND status = 'IN_REVIEW'
                        """)
                .param("status", merged ? "MERGED" : "SUBMITTED").param("eventId", eventId).param("id", id)
                .update() == 1;
    }

    /** 复核驳回。 */
    public boolean markRejected(long id) {
        return jdbc.sql("""
                        UPDATE obstacle_report SET status = 'REJECTED'
                        WHERE id = :id AND status IN ('IN_REVIEW', 'SUBMITTED', 'MERGED')
                        """)
                .param("id", id)
                .update() == 1;
    }

    /** 只有识别完成（成功或失败）的草稿能提交；返回 false 表示状态已变（如重复提交）。 */
    public boolean markSubmitted(long id, boolean merged, String typeCode, int severity, LocalDate endDate, long eventId,
                                 OffsetDateTime at) {
        return jdbc.sql("""
                        UPDATE obstacle_report SET status = :status, user_type_code = :code, user_severity = :severity,
                            reported_end_at = :endDate, event_id = :eventId, submitted_at = :at
                        WHERE id = :id AND status IN ('AI_DONE', 'AI_FAILED')
                        """)
                .param("status", merged ? "MERGED" : "SUBMITTED").param("code", typeCode)
                .param("severity", severity).param("endDate", endDate).param("eventId", eventId).param("at", at)
                .param("id", id)
                .update() == 1;
    }

    /**
     * 每条上报帮助路线绕开障碍的次数（FR-U04）：它融合进的事件在它提交之后被路线绕开的次数。
     * 只算融合过的上报（提交或合并），被驳回、还在复核的不算。没有记录的上报不在结果里。
     */
    public Map<Long, Long> detourCounts(Collection<Long> reportIds) {
        if (reportIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Long> out = new HashMap<>();
        jdbc.sql("""
                        SELECT r.id, count(d.id) AS n
                        FROM obstacle_report r
                        JOIN route_detour d ON d.event_id = r.event_id AND d.created_at >= coalesce(r.submitted_at, r.created_at)
                        WHERE r.id IN (:ids) AND r.status IN ('SUBMITTED', 'MERGED')
                        GROUP BY r.id
                        """)
                .param("ids", reportIds)
                .query((rs, i) -> out.put(rs.getLong("id"), rs.getLong("n")))
                .list();
        return out;
    }

    /** 一个用户的上报合计帮助绕行的次数；同一次绕行算过一次就不再算（同一事件上报过两次时不重复计）。 */
    public long detourTotal(long userId) {
        return jdbc.sql("""
                        SELECT count(DISTINCT d.id)
                        FROM obstacle_report r
                        JOIN route_detour d ON d.event_id = r.event_id AND d.created_at >= coalesce(r.submitted_at, r.created_at)
                        WHERE r.user_id = :userId AND r.status IN ('SUBMITTED', 'MERGED')
                        """)
                .param("userId", userId)
                .query(Long.class).single();
    }

    private static ReportRow map(ResultSet rs, int rowNum) throws SQLException {
        return new ReportRow(rs.getLong("id"), rs.getLong("user_id"), rs.getString("status"),
                rs.getDouble("lng"), rs.getDouble("lat"), rs.getObject("accuracy_m", Double.class),
                rs.getObject("heading_deg", Double.class), rs.getString("ai_result"), rs.getString("ai_model"),
                rs.getObject("ai_prob", Double.class), rs.getString("user_type_code"),
                rs.getObject("user_severity", Integer.class), rs.getObject("reported_end_at", LocalDate.class),
                rs.getObject("event_id", Long.class), rs.getObject("created_at", OffsetDateTime.class),
                rs.getString("media_key"), rs.getString("media_public_key"), rs.getObject("phash", Long.class),
                rs.getString("loc_source"), rs.getObject("ai_done_at", OffsetDateTime.class),
                rs.getObject("submitted_at", OffsetDateTime.class));
    }
}
