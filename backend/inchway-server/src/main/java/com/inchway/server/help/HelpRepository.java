package com.inchway.server.help;

import com.inchway.server.help.HelpTypes.NeedType;
import com.inchway.server.help.HelpTypes.Party;
import com.inchway.server.help.HelpTypes.Status;
import com.inchway.server.privacy.PiiCipher;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 求助表的读写。状态变化都是带版本号的条件更新：并发时只有一个人成功（例如两位志愿者同时接单）。 */
@Repository
public class HelpRepository {

    record HelpRow(long id, long requesterId, String requesterName, Status status, NeedType needType, String note,
                   double lng, double lat, int radiusM, Long volunteerId, String volunteerName,
                   OffsetDateTime broadcastAt, OffsetDateTime createdAt, OffsetDateTime matchedAt,
                   OffsetDateTime arrivedAt, OffsetDateTime finishedAt, int version) {
    }

    record NearbyRow(HelpRow help, double distanceM) {
    }

    private static final String SELECT = """
            SELECT h.id, h.requester_id, r.display_name AS requester_name, h.status, h.need_type, h.note, h.note_enc,
                   ST_X(h.geom) AS lng, ST_Y(h.geom) AS lat, h.radius_m, h.volunteer_id,
                   v.display_name AS volunteer_name, h.broadcast_at, h.created_at, h.matched_at, h.arrived_at,
                   h.finished_at, h.version
            FROM help_request h
            JOIN sys_user r ON r.id = h.requester_id
            LEFT JOIN sys_user v ON v.id = h.volunteer_id
            """;

    private final JdbcClient jdbc;
    private final PiiCipher cipher;

    public HelpRepository(JdbcClient jdbc, PiiCipher cipher) {
        this.jdbc = jdbc;
        this.cipher = cipher;
    }

    Optional<HelpRow> find(long id) {
        return jdbc.sql(SELECT + " WHERE h.id = :id").param("id", id).query(this::map).optional();
    }

    Optional<HelpRow> findByIdempotencyKey(String key) {
        return jdbc.sql(SELECT + " WHERE h.idempotency_key = :key").param("key", key)
                .query(this::map).optional();
    }

    Optional<HelpRow> findOpenByRequester(long userId) {
        return jdbc.sql(SELECT + " WHERE h.requester_id = :u AND h.status IN ('BROADCASTING', 'MATCHED', 'IN_SERVICE')")
                .param("u", userId).query(this::map).optional();
    }

    Optional<HelpRow> findOpenByVolunteer(long userId) {
        return jdbc.sql(SELECT + " WHERE h.volunteer_id = :u AND h.status IN ('MATCHED', 'IN_SERVICE')")
                .param("u", userId).query(this::map).optional();
    }

    /** 检查该用户作为求助者或志愿者是否存在进行中的求助（撤回 HELP 同意前检查）。 */
    public boolean hasOpenHelp(long userId) {
        Boolean exists = jdbc.sql("""
                        SELECT EXISTS (
                          SELECT 1 FROM help_request
                          WHERE (requester_id = :u AND status IN ('BROADCASTING', 'MATCHED', 'IN_SERVICE'))
                             OR (volunteer_id = :u AND status IN ('MATCHED', 'IN_SERVICE'))
                        )
                        """)
                .param("u", userId)
                .query(Boolean.class)
                .single();
        return Boolean.TRUE.equals(exists);
    }

    /** 撤回 HELP 同意时抹去该用户作为求助者的已结束求助备注，并确保位置已粗化到约 200 米。 */
    public int anonymizeClosedByRequester(long userId, Instant now) {
        return jdbc.sql("""
                        UPDATE help_request
                        SET note = NULL,
                            note_enc = NULL,
                            geom = CASE WHEN coarsened_at IS NULL THEN ST_SnapToGrid(geom, 0.002) ELSE geom END,
                            coarsened_at = COALESCE(coarsened_at, :now),
                            anonymized_at = COALESCE(anonymized_at, :now)
                        WHERE requester_id = :u
                          AND status IN ('FINISHED', 'CANCELLED', 'ESCALATED')
                        """)
                .param("u", userId).param("now", odt(now))
                .update();
    }

    /**
     * 写入求助记录：备注只加密写 {@code note_enc}（明文列 {@code note} 写 NULL）。
     * 进行中的求助要做空间查询（{@code ST_DWithin}），发起位置在此期间只能明文保存，结束时再粗化到约 200 米。
     */
    long insert(long requesterId, NeedType type, String note, double lng, double lat, int radiusM, String key,
                Instant now) {
        String noteEnc = cipher.encrypt(note);
        return jdbc.sql("""
                        INSERT INTO help_request (requester_id, status, need_type, note, note_enc, geom, radius_m,
                            idempotency_key, broadcast_at, created_at)
                        VALUES (:u, 'BROADCASTING', :type, NULL, :noteEnc, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326),
                            :radius, :key, :now, :now)
                        RETURNING id
                        """)
                .param("u", requesterId).param("type", type.name()).param("noteEnc", noteEnc)
                .param("lng", lng).param("lat", lat).param("radius", radiusM).param("key", key)
                .param("now", odt(now))
                .query(Long.class).single();
    }

    /** 接单：只有还在广播、版本号没变时成功。 */
    boolean accept(long id, int version, long volunteerId, Instant now) {
        return jdbc.sql("""
                        UPDATE help_request SET status = 'MATCHED', volunteer_id = :v, matched_at = :now,
                            version = version + 1
                        WHERE id = :id AND status = 'BROADCASTING' AND version = :version
                        """)
                .param("v", volunteerId).param("now", odt(now)).param("id", id).param("version", version)
                .update() == 1;
    }

    boolean arrive(long id, int version, Instant now) {
        return jdbc.sql("""
                        UPDATE help_request SET status = 'IN_SERVICE', arrived_at = :now, version = version + 1
                        WHERE id = :id AND status = 'MATCHED' AND version = :version
                        """)
                .param("now", odt(now)).param("id", id).param("version", version).update() == 1;
    }

    boolean finish(long id, int version, Instant now) {
        return jdbc.sql("""
                        UPDATE help_request SET status = 'FINISHED', finished_at = :now,
                            geom = ST_SnapToGrid(geom, 0.002), coarsened_at = :now, version = version + 1
                        WHERE id = :id AND status IN ('MATCHED', 'IN_SERVICE') AND version = :version
                        """)
                .param("now", odt(now)).param("id", id).param("version", version).update() == 1;
    }

    boolean cancel(long id, int version, Party by, Instant now) {
        return jdbc.sql("""
                        UPDATE help_request SET status = 'CANCELLED', cancelled_by = :by, finished_at = :now,
                            geom = ST_SnapToGrid(geom, 0.002), coarsened_at = :now, version = version + 1
                        WHERE id = :id AND status IN ('BROADCASTING', 'MATCHED') AND version = :version
                        """)
                .param("by", by.name()).param("now", odt(now)).param("id", id).param("version", version)
                .update() == 1;
    }

    /** 扩大广播半径并重新开始计时。 */
    boolean widen(long id, int version, int radiusM, Instant now) {
        return jdbc.sql("""
                        UPDATE help_request SET radius_m = :r, broadcast_at = :now, version = version + 1
                        WHERE id = :id AND status = 'BROADCASTING' AND version = :version
                        """)
                .param("r", radiusM).param("now", odt(now)).param("id", id).param("version", version)
                .update() == 1;
    }

    /** 扩大范围后仍无人接单。 */
    boolean escalate(long id, int version, Instant now) {
        return jdbc.sql("""
                        UPDATE help_request SET status = 'ESCALATED', finished_at = :now,
                            geom = ST_SnapToGrid(geom, 0.002), coarsened_at = :now, version = version + 1
                        WHERE id = :id AND status = 'BROADCASTING' AND version = :version
                        """)
                .param("now", odt(now)).param("id", id).param("version", version).update() == 1;
    }

    /** 广播已满一个窗口的求助（该扩大范围或结束广播）。 */
    List<HelpRow> dueBroadcasts(Instant broadcastBefore) {
        return jdbc.sql(SELECT + " WHERE h.status = 'BROADCASTING' AND h.broadcast_at <= :t ORDER BY h.broadcast_at")
                .param("t", odt(broadcastBefore)).query(this::map).list();
    }

    /** 半径覆盖到这个位置的、正在广播的求助（志愿者轮询用），按距离排序。 */
    List<NearbyRow> broadcastingCovering(double lng, double lat, long excludeRequesterId) {
        return jdbc.sql(SELECT.replace("FROM help_request h", ", ST_Distance(h.geom::geography, "
                                + "ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography) AS d FROM help_request h") + """
                         WHERE h.status = 'BROADCASTING' AND h.requester_id <> :me
                           AND ST_DWithin(h.geom::geography, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)::geography,
                                          h.radius_m)
                         ORDER BY d
                         LIMIT 20
                        """)
                .param("lng", lng).param("lat", lat).param("me", excludeRequesterId)
                .query((rs, i) -> new NearbyRow(map(rs, i), rs.getDouble("d")))
                .list();
    }

    private HelpRow map(ResultSet rs, int i) throws SQLException {
        String noteEnc = rs.getString("note_enc");
        String note = noteEnc != null ? cipher.decrypt(noteEnc) : rs.getString("note");
        return new HelpRow(rs.getLong("id"), rs.getLong("requester_id"), rs.getString("requester_name"),
                Status.valueOf(rs.getString("status")), NeedType.valueOf(rs.getString("need_type")),
                note, rs.getDouble("lng"), rs.getDouble("lat"), rs.getInt("radius_m"),
                rs.getObject("volunteer_id", Long.class), rs.getString("volunteer_name"),
                rs.getObject("broadcast_at", OffsetDateTime.class), rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("matched_at", OffsetDateTime.class), rs.getObject("arrived_at", OffsetDateTime.class),
                rs.getObject("finished_at", OffsetDateTime.class), rs.getInt("version"));
    }

    private static OffsetDateTime odt(Instant t) {
        return OffsetDateTime.ofInstant(t, ZoneOffset.UTC);
    }
}
