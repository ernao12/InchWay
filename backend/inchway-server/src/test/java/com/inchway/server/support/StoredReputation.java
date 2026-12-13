package com.inchway.server.support;

import com.inchway.fusion.Reputation;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 测试里直接读 user_reputation：表里存的 α、β 和更新时间。服务端用到信誉时先按遗忘收缩到当时（规划 §6.2.5），
 * 期望值用 {@link #at} 按同一个公式算。
 *
 * @param value     存的 α、β；没有记录的用户是新用户（3, 2），收缩后不变
 * @param updatedAt 存的更新时间；没有记录时为 null
 */
public record StoredReputation(Reputation value, Instant updatedAt) {

    public static StoredReputation of(JdbcClient jdbc, String username) {
        return jdbc.sql("""
                        SELECT r.alpha, r.beta, r.updated_at FROM user_reputation r JOIN sys_user u ON u.id = r.user_id
                        WHERE u.username = :username
                        """)
                .param("username", username)
                .query((rs, i) -> new StoredReputation(new Reputation(rs.getDouble("alpha"), rs.getDouble("beta")),
                        rs.getObject("updated_at", OffsetDateTime.class).toInstant()))
                .optional()
                .orElseGet(() -> new StoredReputation(Reputation.newUser(), null));
    }

    /** 收缩到 t 时的信誉；没有记录或 t 不晚于更新时间时不收缩（和服务端一致）。 */
    public Reputation at(Instant t) {
        return updatedAt == null || !t.isAfter(updatedAt) ? value : value.shrink(Duration.between(updatedAt, t));
    }
}
