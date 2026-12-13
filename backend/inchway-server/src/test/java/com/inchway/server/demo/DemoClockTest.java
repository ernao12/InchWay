package com.inchway.server.demo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.inchway.fusion.VirtualClock;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 用 fusion-core 的 VirtualClock 充当“真实时间”，精确检查演示时钟的换算。 */
class DemoClockTest {

    private static final Instant START = Instant.parse("2026-11-28T00:00:00Z");

    private final VirtualClock real = new VirtualClock(START);
    private final DemoClock demo = new DemoClock(real);

    @Test
    @DisplayName("刚创建时与真实时间一致，倍速 ×1")
    void startsAtRealTime() {
        assertEquals(START, demo.instant());
        assertEquals(1, demo.speed());
        real.advance(Duration.ofSeconds(10));
        assertEquals(START.plusSeconds(10), demo.instant());
        assertEquals(Duration.ZERO, demo.offset());
    }

    @Test
    @DisplayName("×3600：真实 1 秒 = 演示 1 小时")
    void speedMultipliesElapsedTime() {
        demo.setSpeed(3600);
        real.advance(Duration.ofSeconds(2));
        assertEquals(START.plus(Duration.ofHours(2)), demo.instant());
        assertEquals(Duration.ofHours(2).minusSeconds(2), demo.offset());
    }

    @Test
    @DisplayName("改倍速时从当前演示时刻接着走，时间连续不跳")
    void changingSpeedKeepsContinuity() {
        demo.setSpeed(60);
        real.advance(Duration.ofSeconds(10));
        Instant before = demo.instant();
        assertEquals(START.plusSeconds(600), before);
        demo.setSpeed(1);
        assertEquals(before, demo.instant(), "切换瞬间不跳");
        real.advance(Duration.ofSeconds(1));
        assertEquals(before.plusSeconds(1), demo.instant());
    }

    @Test
    @DisplayName("向前跳一段时间，倍速不变；不能倒退，也不能一次跳太多")
    void advance() {
        demo.setSpeed(60);
        demo.advance(Duration.ofHours(1));
        assertEquals(START.plus(Duration.ofHours(1)), demo.instant());
        assertEquals(60, demo.speed());
        assertThrows(IllegalArgumentException.class, () -> demo.advance(Duration.ofSeconds(-1)));
        assertThrows(IllegalArgumentException.class, () -> demo.advance(Duration.ofDays(31)));
    }

    @Test
    @DisplayName("复位回到真实时间、倍速 ×1")
    void reset() {
        demo.setSpeed(3600);
        real.advance(Duration.ofSeconds(5));
        demo.advance(Duration.ofDays(1));
        demo.reset();
        assertEquals(real.instant(), demo.instant());
        assertEquals(1, demo.speed());
    }

    @Test
    @DisplayName("倍速取 1–86400")
    void rejectsBadSpeed() {
        assertThrows(IllegalArgumentException.class, () -> demo.setSpeed(0));
        assertThrows(IllegalArgumentException.class, () -> demo.setSpeed(86_401));
    }

    @Test
    @DisplayName("换时区后共享同一个演示时间")
    void withZoneSharesState() {
        Clock shanghai = demo.withZone(ZoneId.of("Asia/Shanghai"));
        demo.advance(Duration.ofMinutes(30));
        assertEquals(demo.instant(), shanghai.instant());
        assertEquals(ZoneId.of("Asia/Shanghai"), shanghai.getZone());
    }
}
