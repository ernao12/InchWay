package com.inchway.server.help;

import com.inchway.server.help.HelpTypes.NeedType;
import com.inchway.server.help.HelpTypes.Party;
import com.inchway.server.help.HelpTypes.Status;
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
            SELECT h.id, h.requester_id, r.display_name AS requester_name, h.status, h.need_type, h.note,
                   ST_X(h.geom) AS lng, ST_Y(h.geom) AS lat, h.radius_m, h.volunteer_id,
                   v.display_name AS volunteer_name, h.broadcast_at, h.created_at, h.matched_at, h.arrived_at,
                   h.finished_at, h.version
            FROM help_request h
            JOIN sys_user r ON r.id = h.requester_id
            LEFT JOIN sys_user v ON v.id = h.volunteer_id
            """;

    private final JdbcClient jdbc;

    public HelpRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<HelpRow> find(long id) {
        return jdbc.sql(SELECT + " WHERE h.id = :id").param("id", id).query(HelpRepository::map).optional();
    }

    Optional<HelpRow> findByIdempotencyKey(String key) {
        return jdbc.sql(SELECT + " WHERE h.idempotency_key = :key").param("key", key)
                .query(HelpRepository::map).optional();
    }

    Optional<HelpRow> findOpenByRequester(long userId) {
        return jdbc.sql(SELECT + " WHERE h.requester_id = :u AND h.status IN ('BROADCASTING', 'MATCHED', 'IN_SERVICE')")
                .param("u", userId).query(HelpRepository::map).optional();
    }

    Optional<HelpRow> findOpenByVolunteer(long userId) {
        return jdbc.sql(SELECT + " WHERE h.volunteer_id = :u AND h.status IN ('MATCHED', 'IN_SERVICE')")
                .param("u", userId).query(HelpRepository::map).optional();
    }

    long insert(long requesterId, NeedType type, String note, double lng, double lat, int radiusM, String key,
                Instant now) {
        return jdbc.sql("""
                        INSERT INTO help_request (requester_id, status, need_type, note, geom, radius_m, idempotency_key,
                            broadcast_at, created_at)
                        VALUES (:u, 'BROADCASTING', :type, :note, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326), :radius,
                            :key, :now, :now)
                        RETURNING id
                        """)
                .param("u", requesterId).param("type", type.name()).param("note", note)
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
                        UPDATE help_request SET status = 'FINISHED', finished_at = :now, version = version + 1
                        WHERE id = :id AND status IN ('MATCHED', 'IN_SERVICE') AND version = :version
                        """)
                .param("now", odt(now)).param("id", id).param("version", version).update() == 1;
    }

    boolean cancel(long id, int version, Party by, Instant now) {
        return jdbc.sql("""
                        UPDATE help_request SET status = 'CANCELLED', cancelled_by = :by, finished_at = :now,
                            version = version + 1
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
                        UPDATE help_request SET status = 'ESCALATED', finished_at = :now, version = version + 1
                        WHERE id = :id AND status = 'BROADCASTING' AND version = :version
                        """)
                .param("now", odt(now)).param("id", id).param("version", version).update() == 1;
    }

    /** 广播已满一个窗口的求助（该扩大范围或结束广播）。 */
    List<HelpRow> dueBroadcasts(Instant broadcastBefore) {
        return jdbc.sql(SELECT + " WHERE h.status = 'BROADCASTING' AND h.broadcast_at <= :t ORDER BY h.broadcast_at")
                .param("t", odt(broadcastBefore)).query(HelpRepository::map).list();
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

    private static HelpRow map(ResultSet rs, int i) throws SQLException {
        return new HelpRow(rs.getLong("id"), rs.getLong("requester_id"), rs.getString("requester_name"),
                Status.valueOf(rs.getString("status")), NeedType.valueOf(rs.getString("need_type")),
                rs.getString("note"), rs.getDouble("lng"), rs.getDouble("lat"), rs.getInt("radius_m"),
                rs.getObject("volunteer_id", Long.class), rs.getString("volunteer_name"),
                rs.getObject("broadcast_at", OffsetDateTime.class), rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("matched_at", OffsetDateTime.class), rs.getObject("arrived_at", OffsetDateTime.class),
                rs.getObject("finished_at", OffsetDateTime.class), rs.getInt("version"));
    }

    private static OffsetDateTime odt(Instant t) {
        return OffsetDateTime.ofInstant(t, ZoneOffset.UTC);
    }
}
