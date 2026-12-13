package com.inchway.server.obstacle;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.inchway.fusion.Reputation;
import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.RequiresDatabase;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/**
 * 信誉遗忘（FR-S05、规划 §6.2.5）：表里存 updated_at 那一刻的 α、β，读写时按经过的时间向先验收缩，
 * 和 fusion-core 的 {@link Reputation#shrink} 算出的一致。
 *
 * <p>每个测试新建一个用户，在事务里跑完后回滚，不影响其他测试用的账号。时刻取到微秒，和库里存的精度一致。
 */
@RequiresDatabase
@Transactional
class ReputationForgettingDbTest extends AbstractDbTest {

    private static final double EPS = 1e-9;
    private static final Duration WEEK = Duration.ofDays(7);

    @Autowired
    private ReputationRepository reputations;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private Clock clock;

    @Test
    @DisplayName("一年没有新结论：超出先验的部分剩 0.98^52 ≈ 35%，信誉从 0.87 回落到 0.76；只读不改表")
    void idleYearShrinksTowardPrior() {
        Instant now = now();
        long user = newUser();
        store(user, 13, 2, now.minus(WEEK.multipliedBy(52)));

        Reputation r = reputations.find(user, now);
        assertReputation(new Reputation(13, 2).shrink(WEEK.multipliedBy(52)), r);
        assertEquals(3 + 10 * Math.pow(0.98, 52), r.alpha(), EPS);
        assertEquals(2, r.beta(), EPS, "β 没有超出先验，不变");
        assertEquals(0.76, r.reliability(), 0.01);
        assertReputation(new Reputation(13, 2), stored(user));
    }

    @Test
    @DisplayName("30 周没有新结论后被驳回：先收缩到当前再 β + 2；返回值、库里存的、再读一次都一样，不会重复收缩")
    void writeShrinksBeforeAdding() {
        Instant now = now();
        long user = newUser();
        store(user, 13, 2, now.minus(WEEK.multipliedBy(30)));

        Reputation expected = new Reputation(13, 2).shrink(WEEK.multipliedBy(30)).reportRejected();
        assertReputation(expected, reputations.recordRejected(user, now));
        assertReputation(expected, stored(user));
        assertEquals(now, storedAt(user));
        assertReputation(expected, reputations.find(user, now));
    }

    @Test
    @DisplayName("否认被证实：α 也一起收缩，β 收缩后 + 1")
    void refutedDenialShrinksAlphaToo() {
        Instant now = now();
        long user = newUser();
        store(user, 8, 4, now.minus(WEEK.multipliedBy(10)));
        long eventId = newEvent(now.minus(Duration.ofHours(2)));
        deny(eventId, user, now.minus(Duration.ofHours(1)));

        assertEquals(List.of(user), reputations.recordDenialsRefuted(eventId, Instant.EPOCH, now, now));
        assertReputation(new Reputation(8, 4).shrink(WEEK.multipliedBy(10)).denialRefuted(), stored(user));
        assertEquals(now, storedAt(user));
    }

    @Test
    @DisplayName("演示时钟往回调（updated_at 晚于当前）：读写都不收缩、不报错，更新时间改成当前")
    void clockMovedBackDoesNotShrink() {
        Instant now = now();
        long user = newUser();
        store(user, 13, 2, now.plus(WEEK.multipliedBy(3)));

        assertReputation(new Reputation(13, 2), reputations.find(user, now));
        assertReputation(new Reputation(14, 2), reputations.recordConfirmed(user, now));
        assertEquals(now, storedAt(user));
    }

    @Test
    @DisplayName("新用户没有记录：读到先验 0.6，第一次写入直接在先验上加")
    void newUserStartsFromPrior() {
        Instant now = now();
        long user = newUser();

        assertReputation(Reputation.newUser(), reputations.find(user, now));
        assertReputation(new Reputation(4, 2), reputations.recordConfirmed(user, now));
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private long newUser() {
        String name = "forget-" + UUID.randomUUID().toString().substring(0, 8);
        return jdbc.sql("INSERT INTO sys_user (username, display_name, role) VALUES (:name, :name, 'PUBLIC') RETURNING id")
                .param("name", name).query(Long.class).single();
    }

    private void store(long user, double alpha, double beta, Instant updatedAt) {
        jdbc.sql("INSERT INTO user_reputation (user_id, alpha, beta, updated_at) VALUES (:id, :alpha, :beta, :at)")
                .param("id", user).param("alpha", alpha).param("beta", beta).param("at", odt(updatedAt))
                .update();
    }

    /** 已失效的事件，坐标在 (0.01, 0.01)：不会和其他测试的上报关联；事务结束后回滚。 */
    private long newEvent(Instant at) {
        return jdbc.sql("""
                        INSERT INTO obstacle_event (type_code, severity, status, geom, log_odds, log_odds_at,
                                                    first_seen_at, last_evidence_at)
                        VALUES ('A03', 3, 'EXPIRED', ST_SetSRID(ST_MakePoint(0.01, 0.01), 4326), 0, :at, :at, :at)
                        RETURNING id
                        """)
                .param("at", odt(at)).query(Long.class).single();
    }

    private void deny(long eventId, long user, Instant at) {
        jdbc.sql("""
                        INSERT INTO obstacle_evidence (event_id, kind, user_id, delta_log_odds, log_odds_after,
                                                       status_after, created_at)
                        VALUES (:event, 'DENY', :user, -0.5, -0.5, 'EXPIRED', :at)
                        """)
                .param("event", eventId).param("user", user).param("at", odt(at)).update();
    }

    private Reputation stored(long user) {
        return jdbc.sql("SELECT alpha, beta FROM user_reputation WHERE user_id = :id").param("id", user)
                .query((rs, i) -> new Reputation(rs.getDouble("alpha"), rs.getDouble("beta"))).single();
    }

    private Instant storedAt(long user) {
        return jdbc.sql("SELECT updated_at FROM user_reputation WHERE user_id = :id").param("id", user)
                .query((rs, i) -> rs.getObject("updated_at", OffsetDateTime.class)).single().toInstant();
    }

    private static void assertReputation(Reputation expected, Reputation actual) {
        assertEquals(expected.alpha(), actual.alpha(), EPS, "α");
        assertEquals(expected.beta(), actual.beta(), EPS, "β");
    }

    private static OffsetDateTime odt(Instant t) {
        return OffsetDateTime.ofInstant(t, ZoneOffset.UTC);
    }
}
