package com.inchway.server.obstacle;

import com.inchway.fusion.Reputation;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 上报者信誉（user_reputation，规划 §6.2.5）；没有记录的用户按新用户（α₀ = 3、β₀ = 2）处理。
 * 复核结论回写用一条 SQL 原子累加，两个审核员同时处理同一用户的上报也不会丢更新；增量取自 {@link Reputation}。
 */
@Repository
public class ReputationRepository {

    private final JdbcClient jdbc;

    public ReputationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Reputation find(long userId) {
        return jdbc.sql("SELECT alpha, beta FROM user_reputation WHERE user_id = :id")
                .param("id", userId)
                .query((rs, i) -> new Reputation(rs.getDouble("alpha"), rs.getDouble("beta")))
                .optional()
                .orElseGet(Reputation::newUser);
    }

    /** 上报被复核证实：α + 1。返回更新后的信誉。 */
    public Reputation recordConfirmed(long userId, Instant now) {
        return add(userId, Reputation.CONFIRM_ALPHA, 0, now);
    }

    /** 上报被复核驳回：β + 2。返回更新后的信誉。 */
    public Reputation recordRejected(long userId, Instant now) {
        return add(userId, 0, Reputation.REJECT_BETA, now);
    }

    private Reputation add(long userId, double deltaAlpha, double deltaBeta, Instant now) {
        return jdbc.sql("""
                        INSERT INTO user_reputation (user_id, alpha, beta, updated_at)
                        VALUES (:id, :alpha0 + :da, :beta0 + :db, :now)
                        ON CONFLICT (user_id) DO UPDATE
                        SET alpha = user_reputation.alpha + :da, beta = user_reputation.beta + :db, updated_at = :now
                        RETURNING alpha, beta
                        """)
                .param("id", userId).param("alpha0", Reputation.ALPHA0).param("beta0", Reputation.BETA0)
                .param("da", deltaAlpha).param("db", deltaBeta)
                .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                .query((rs, i) -> new Reputation(rs.getDouble("alpha"), rs.getDouble("beta")))
                .single();
    }
}
