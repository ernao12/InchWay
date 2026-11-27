package com.inchway.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.inchway.fusion.EventStatus;
import com.inchway.fusion.FusionEngine;
import com.inchway.fusion.FusionParams;
import com.inchway.fusion.LogOdds;
import com.inchway.fusion.ObstacleEvent;
import com.inchway.fusion.TypeParams;
import com.inchway.fusion.VirtualClock;
import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.RequiresDatabase;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 数据库函数 fn_log_odds_at / fn_credibility（迁移 V2）与 Java 引擎 FusionEngine.logOddsAt 交叉验证：
 * 两边的衰减公式必须完全一致，否则地图上的可信度和融合引擎算的不一样。
 */
@RequiresDatabase
class CredibilityFunctionDbTest extends AbstractDbTest {

    private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");
    private static final TypeParams A01 = TypeParams.of("A01", Duration.ofHours(2));
    private static final TypeParams A03 = TypeParams.permanent("A03");
    private static final TypeParams C02 = TypeParams.of("C02", Duration.ofDays(7));

    @Autowired
    private JdbcClient jdbc;

    private final FusionEngine engine = new FusionEngine(FusionParams.defaults(), new VirtualClock(T0));

    @Test
    @DisplayName("按类型半衰期衰减：A01 在 0 到 6 小时之间多个时刻")
    void decayByTypeHalfLife() {
        ObstacleEvent e = event(A01, EventStatus.ACTIVE, 0.9, T0, null);
        for (int minutes : new int[] {0, 30, 60, 120, 240, 334, 360}) {
            assertSqlMatchesJava(e, T0.plus(Duration.ofMinutes(minutes)));
        }
    }

    @Test
    @DisplayName("永久类型不衰减；已结束的事件冻结")
    void permanentAndFinishedEventsDoNotDecay() {
        assertSqlMatchesJava(event(A03, EventStatus.ACTIVE, 0.9, T0, null), T0.plus(Duration.ofDays(30)));
        assertSqlMatchesJava(event(A01, EventStatus.EXPIRED, 0.39, T0, null), T0.plus(Duration.ofDays(1)));
        assertSqlMatchesJava(event(A01, EventStatus.RESOLVED, 0.02, T0, null), T0.plus(Duration.ofDays(1)));
    }

    @Test
    @DisplayName("有期限的事件：到期前不衰减，到期后按 24 小时半衰期衰减")
    void expectedEnd() {
        Instant end = T0.plus(Duration.ofDays(3));
        ObstacleEvent e = event(C02, EventStatus.ACTIVE, 0.896, T0, end);
        for (Duration d : List.of(Duration.ofDays(2), Duration.ofDays(3), Duration.ofDays(4), Duration.ofDays(5))) {
            assertSqlMatchesJava(e, T0.plus(d));
        }
        // 最近一次更新晚于到期时刻时，衰减从最近一次更新算起
        ObstacleEvent late = event(C02, EventStatus.PENDING, 0.7, end.plus(Duration.ofHours(10)), end);
        assertSqlMatchesJava(late, end.plus(Duration.ofHours(30)));
    }

    @Test
    @DisplayName("fn_credibility = sigmoid(fn_log_odds_at)")
    void credibilityIsSigmoidOfLogOdds() {
        ObstacleEvent e = event(A01, EventStatus.ACTIVE, 0.9, T0, null);
        Instant t = T0.plus(Duration.ofHours(3));
        Double p = jdbc.sql("""
                SELECT fn_credibility(?::double precision, ?::timestamptz, ?::varchar, ?::double precision,
                                      ?::double precision, ?::timestamptz, ?::timestamptz)
                """)
                .params(args(e, t))
                .query(Double.class).single();
        assertEquals(LogOdds.sigmoid(engine.logOddsAt(e, t)), p, 1e-12);
    }

    private void assertSqlMatchesJava(ObstacleEvent e, Instant t) {
        Double sql = jdbc.sql("""
                SELECT fn_log_odds_at(?::double precision, ?::timestamptz, ?::varchar, ?::double precision,
                                      ?::double precision, ?::timestamptz, ?::timestamptz)
                """)
                .params(args(e, t))
                .query(Double.class).single();
        assertEquals(engine.logOddsAt(e, t), sql, 1e-9, e.type().code() + " " + e.status() + " @ " + t);
    }

    private static List<Object> args(ObstacleEvent e, Instant t) {
        Duration hl = e.type().halfLife();
        return Arrays.asList(
                e.logOdds(),
                odt(e.logOddsAt()),
                e.status().name(),
                e.type().prior(),
                hl == null ? null : hl.getSeconds() / 3600.0,
                e.expectedEndAt() == null ? null : odt(e.expectedEndAt()),
                odt(t));
    }

    private static ObstacleEvent event(TypeParams type, EventStatus status, double p, Instant at, Instant end) {
        return ObstacleEvent.restore(type, status, LogOdds.logit(p), at, T0, at, null, end, List.of(), Set.of());
    }

    private static OffsetDateTime odt(Instant i) {
        return OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
