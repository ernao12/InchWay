package com.inchway.server.privacy;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code user_consent} 表的读写。 */
@Repository
public class ConsentRepository {

    public record ConsentRow(long userId, ConsentScope scope, String policyVersion,
                             OffsetDateTime grantedAt, OffsetDateTime revokedAt) {
    }

    private final JdbcClient jdbc;

    public ConsentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<ConsentRow> findByUser(long userId) {
        return jdbc.sql("""
                        SELECT user_id, scope, policy_version, granted_at, revoked_at
                        FROM user_consent
                        WHERE user_id = :u
                        """)
                .param("u", userId)
                .query(ConsentRepository::map)
                .list();
    }

    Optional<ConsentRow> find(long userId, ConsentScope scope) {
        return jdbc.sql("""
                        SELECT user_id, scope, policy_version, granted_at, revoked_at
                        FROM user_consent
                        WHERE user_id = :u AND scope = :s
                        """)
                .param("u", userId).param("s", scope.name())
                .query(ConsentRepository::map)
                .optional();
    }

    boolean hasActiveConsent(long userId, ConsentScope scope, String policyVersion) {
        Boolean ok = jdbc.sql("""
                        SELECT EXISTS (
                          SELECT 1 FROM user_consent
                          WHERE user_id = :u AND scope = :s AND policy_version = :v AND revoked_at IS NULL
                        )
                        """)
                .param("u", userId).param("s", scope.name()).param("v", policyVersion)
                .query(Boolean.class)
                .single();
        return Boolean.TRUE.equals(ok);
    }

    void upsertGrant(long userId, ConsentScope scope, String policyVersion, Instant now) {
        jdbc.sql("""
                        INSERT INTO user_consent (user_id, scope, policy_version, granted_at, revoked_at)
                        VALUES (:u, :s, :v, :now, NULL)
                        ON CONFLICT (user_id, scope) DO UPDATE
                        SET policy_version = EXCLUDED.policy_version,
                            granted_at     = EXCLUDED.granted_at,
                            revoked_at     = NULL
                        """)
                .param("u", userId).param("s", scope.name()).param("v", policyVersion)
                .param("now", odt(now))
                .update();
    }

    int revoke(long userId, ConsentScope scope, Instant now) {
        return jdbc.sql("""
                        UPDATE user_consent
                        SET revoked_at = :now
                        WHERE user_id = :u AND scope = :s AND revoked_at IS NULL
                        """)
                .param("u", userId).param("s", scope.name()).param("now", odt(now))
                .update();
    }

    private static ConsentRow map(ResultSet rs, int i) throws SQLException {
        return new ConsentRow(
                rs.getLong("user_id"),
                ConsentScope.valueOf(rs.getString("scope")),
                rs.getString("policy_version"),
                rs.getObject("granted_at", OffsetDateTime.class),
                rs.getObject("revoked_at", OffsetDateTime.class));
    }

    private static OffsetDateTime odt(Instant t) {
        return OffsetDateTime.ofInstant(t, ZoneOffset.UTC);
    }
}
