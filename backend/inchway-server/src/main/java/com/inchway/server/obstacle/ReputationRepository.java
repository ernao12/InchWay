package com.inchway.server.obstacle;

import com.inchway.fusion.Reputation;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 上报者信誉（user_reputation，规划 §6.2.5）；没有记录的用户按新用户（α₀ = 3、β₀ = 2）处理。
 *
 * <p>遗忘（α、β 每周向先验收缩 2%）用到时再算，不跑定时任务：表里存的是 updated_at 那一刻的 α、β，
 * 读的时候按经过的时间用 {@link Reputation#shrink} 收缩到当前时刻；写的时候在同一条 SQL 里先收缩到当前时刻
 * 再加增量，公式相同。演示时钟往回调时 updated_at 可能晚于当前时刻，经过时间按 0 算。
 *
 * <p>复核结论回写用一条 SQL 原子累加，两个审核员同时处理同一用户的上报也不会丢更新；增量取自 {@link Reputation}。
 */
@Repository
public class ReputationRepository {

    /** 收缩系数 (1 − 2%)^周数，周数 = 距 updated_at 的秒数 ÷ 一周的秒数，不小于 0；和 {@link Reputation#shrink} 一致。 */
    private static final String KEEP = "power(:keep, GREATEST(0, extract(epoch FROM CAST(:now AS timestamptz)"
            + " - user_reputation.updated_at))::float8 / :weekSeconds)";

    private final JdbcClient jdbc;

    public ReputationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 当前信誉：存的 α、β 按距 updated_at 经过的时间收缩到 now。只读，不改表。 */
    public Reputation find(long userId, Instant now) {
        return jdbc.sql("SELECT alpha, beta, updated_at FROM user_reputation WHERE user_id = :id")
                .param("id", userId)
                .query((rs, i) -> new Reputation(rs.getDouble("alpha"), rs.getDouble("beta"))
                        .shrink(elapsed(rs.getObject("updated_at", OffsetDateTime.class).toInstant(), now)))
                .optional()
                .orElseGet(Reputation::newUser);
    }

    /** 上报被复核证实：收缩到 now 后 α + 1。返回更新后的信誉。 */
    public Reputation recordConfirmed(long userId, Instant now) {
        return add(userId, Reputation.CONFIRM_ALPHA, 0, now);
    }

    /** 上报被复核驳回：收缩到 now 后 β + 2。返回更新后的信誉。 */
    public Reputation recordRejected(long userId, Instant now) {
        return add(userId, 0, Reputation.REJECT_BETA, now);
    }

    /**
     * 否认了后来被证实的事件：收缩到 now 后 β + 1（§6.2.5）。复核通过时调用，找出这个事件在 (from, to] 内
     * 说过“没了”的用户，每人加一次（同一人说了几次也只加一次）；上一次复核通过之前的否认已经算过，不再重复。
     *
     * @param from 否认时间的下界（不含）
     * @param to   否认时间的上界（含）
     * @param now  本次复核时刻：早于它的最近一次“复核通过”就是上一次
     * @return 被扣分的用户
     */
    public List<Long> recordDenialsRefuted(long eventId, Instant from, Instant to, Instant now) {
        return jdbc.sql("""
                        WITH last_approve AS (
                            SELECT max(created_at) AS t FROM obstacle_evidence
                            WHERE event_id = :eventId AND kind = 'REVIEW_APPROVE' AND created_at < :now
                        ), deniers AS (
                            SELECT DISTINCT v.user_id FROM obstacle_evidence v CROSS JOIN last_approve a
                            WHERE v.event_id = :eventId AND v.kind = 'DENY' AND v.user_id IS NOT NULL
                              AND v.created_at > :from AND v.created_at <= :to
                              AND (a.t IS NULL OR v.created_at > a.t)
                        )
                        INSERT INTO user_reputation (user_id, alpha, beta, updated_at)
                        SELECT user_id, :alpha0, :beta0 + :db, :now FROM deniers
                        ON CONFLICT (user_id) DO UPDATE
                        SET alpha = :alpha0 + (user_reputation.alpha - :alpha0) * %1$s,
                            beta = :beta0 + (user_reputation.beta - :beta0) * %1$s + :db,
                            updated_at = :now
                        RETURNING user_id
                        """.formatted(KEEP))
                .param("eventId", eventId)
                .param("from", OffsetDateTime.ofInstant(from, ZoneOffset.UTC))
                .param("to", OffsetDateTime.ofInstant(to, ZoneOffset.UTC))
                .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                .param("alpha0", Reputation.ALPHA0).param("beta0", Reputation.BETA0)
                .param("keep", 1 - Reputation.WEEKLY_SHRINK).param("weekSeconds", Reputation.WEEK_SECONDS)
                .param("db", Reputation.REFUTED_BETA)
                .query(Long.class)
                .list();
    }

    private Reputation add(long userId, double deltaAlpha, double deltaBeta, Instant now) {
        return jdbc.sql("""
                        INSERT INTO user_reputation (user_id, alpha, beta, updated_at)
                        VALUES (:id, :alpha0 + :da, :beta0 + :db, :now)
                        ON CONFLICT (user_id) DO UPDATE
                        SET alpha = :alpha0 + (user_reputation.alpha - :alpha0) * %1$s + :da,
                            beta = :beta0 + (user_reputation.beta - :beta0) * %1$s + :db,
                            updated_at = :now
                        RETURNING alpha, beta
                        """.formatted(KEEP))
                .param("id", userId).param("alpha0", Reputation.ALPHA0).param("beta0", Reputation.BETA0)
                .param("keep", 1 - Reputation.WEEKLY_SHRINK).param("weekSeconds", Reputation.WEEK_SECONDS)
                .param("da", deltaAlpha).param("db", deltaBeta)
                .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                .query((rs, i) -> new Reputation(rs.getDouble("alpha"), rs.getDouble("beta")))
                .single();
    }

    /** 演示时钟往回调时 updated_at 会晚于 now，经过时间按 0 算。 */
    private static Duration elapsed(Instant from, Instant to) {
        Duration d = Duration.between(from, to);
        return d.isNegative() ? Duration.ZERO : d;
    }
}
