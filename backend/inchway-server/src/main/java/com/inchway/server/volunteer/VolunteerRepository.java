package com.inchway.server.volunteer;

import com.inchway.server.help.HelpTypes.NeedType;
import com.inchway.server.volunteer.VolunteerDtos.Status;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** volunteer 表的读写。状态变化都是带版本号的条件更新。 */
@Repository
public class VolunteerRepository {

    record Row(long userId, String username, String displayName, String role, Status status, List<NeedType> skills,
               String intro, OffsetDateTime appliedAt, OffsetDateTime reviewedAt, String reviewerName,
               String reviewComment, int version) {
    }

    private static final String SELECT = """
            SELECT v.user_id, u.username, u.display_name, u.role, v.status, v.skills, v.intro, v.applied_at,
                   v.reviewed_at, r.display_name AS reviewer_name, v.review_comment, v.version
            FROM volunteer v
            JOIN sys_user u ON u.id = v.user_id
            LEFT JOIN sys_user r ON r.id = v.reviewed_by
            """;

    private final JdbcClient jdbc;

    public VolunteerRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Row> find(long userId) {
        return jdbc.sql(SELECT + " WHERE v.user_id = :id").param("id", userId).query(VolunteerRepository::map)
                .optional();
    }

    /** 新申请。 */
    void insertPending(long userId, List<NeedType> skills, String intro, Instant now) {
        jdbc.sql("""
                        INSERT INTO volunteer (user_id, status, skills, intro, applied_at)
                        VALUES (:id, 'PENDING', CAST(:skills AS varchar(16)[]), :intro, :now)
                        """)
                .param("id", userId).param("skills", names(skills)).param("intro", intro).param("now", odt(now))
                .update();
    }

    /** 审核中修改，或被驳回后重新申请。 */
    boolean reapply(long userId, int version, List<NeedType> skills, String intro, Instant now) {
        return jdbc.sql("""
                        UPDATE volunteer SET status = 'PENDING', skills = CAST(:skills AS varchar(16)[]), intro = :intro,
                            applied_at = :now, reviewed_at = NULL, reviewed_by = NULL, review_comment = NULL,
                            version = version + 1
                        WHERE user_id = :id AND version = :version AND status IN ('PENDING', 'REJECTED')
                        """)
                .param("skills", names(skills)).param("intro", intro).param("now", odt(now))
                .param("id", userId).param("version", version)
                .update() == 1;
    }

    /** 审核结果：from 中的状态才能变成 to；通过时记下资格生效时间。 */
    boolean review(long userId, int version, List<Status> from, Status to, long reviewerId, String comment,
                   Instant now) {
        return jdbc.sql("""
                        UPDATE volunteer SET status = :to, reviewed_at = :now, reviewed_by = :reviewer,
                            review_comment = :comment,
                            verified_at = CASE WHEN :to = 'APPROVED' THEN :now ELSE verified_at END,
                            version = version + 1
                        WHERE user_id = :id AND version = :version AND status IN (:from)
                        """)
                .param("to", to.name()).param("now", odt(now)).param("reviewer", reviewerId)
                .param("comment", comment).param("id", userId).param("version", version)
                .param("from", from.stream().map(Enum::name).toList())
                .update() == 1;
    }

    /** 直接设为已通过（演示账号、管理员把角色改成志愿者时）。 */
    void upsertApproved(long userId, Long reviewerId, Instant now) {
        jdbc.sql("""
                        INSERT INTO volunteer (user_id, status, skills, applied_at, reviewed_at, reviewed_by, verified_at)
                        VALUES (:id, 'APPROVED', ARRAY['GUIDE_CROSSING', 'FIND_ENTRANCE', 'CARRY']::varchar(16)[], :now,
                            :now, :reviewer, :now)
                        ON CONFLICT (user_id) DO UPDATE SET status = 'APPROVED', reviewed_at = :now,
                            reviewed_by = :reviewer, verified_at = COALESCE(volunteer.verified_at, :now),
                            version = volunteer.version + 1
                        """)
                .param("id", userId).param("now", odt(now)).param("reviewer", reviewerId).update();
    }

    /** 管理员把角色从志愿者改走时，资格一并停用。 */
    void suspendIfApproved(long userId, long reviewerId, String comment, Instant now) {
        jdbc.sql("""
                        UPDATE volunteer SET status = 'SUSPENDED', reviewed_at = :now, reviewed_by = :reviewer,
                            review_comment = :comment, version = version + 1
                        WHERE user_id = :id AND status = 'APPROVED'
                        """)
                .param("now", odt(now)).param("reviewer", reviewerId).param("comment", comment).param("id", userId)
                .update();
    }

    List<Row> page(Status status, int page, int size) {
        return jdbc.sql(SELECT + """
                         WHERE (CAST(:status AS varchar) IS NULL OR v.status = CAST(:status AS varchar))
                         ORDER BY v.applied_at DESC, v.user_id DESC
                         LIMIT :size OFFSET :offset
                        """)
                .param("status", status == null ? null : status.name()).param("size", size)
                .param("offset", (long) (page - 1) * size)
                .query(VolunteerRepository::map).list();
    }

    long count(Status status) {
        return jdbc.sql("SELECT count(*) FROM volunteer WHERE (CAST(:status AS varchar) IS NULL OR status = CAST(:status AS varchar))")
                .param("status", status == null ? null : status.name()).query(Long.class).single();
    }

    private static String[] names(List<NeedType> skills) {
        return skills.stream().distinct().map(Enum::name).toArray(String[]::new);
    }

    private static Row map(ResultSet rs, int i) throws SQLException {
        Array a = rs.getArray("skills");
        List<NeedType> skills = Arrays.stream((Object[]) a.getArray()).map(o -> NeedType.valueOf(o.toString())).toList();
        return new Row(rs.getLong("user_id"), rs.getString("username"), rs.getString("display_name"),
                rs.getString("role"), Status.valueOf(rs.getString("status")), skills, rs.getString("intro"),
                rs.getObject("applied_at", OffsetDateTime.class), rs.getObject("reviewed_at", OffsetDateTime.class),
                rs.getString("reviewer_name"), rs.getString("review_comment"), rs.getInt("version"));
    }

    private static OffsetDateTime odt(Instant t) {
        return OffsetDateTime.ofInstant(t, ZoneOffset.UTC);
    }
}
