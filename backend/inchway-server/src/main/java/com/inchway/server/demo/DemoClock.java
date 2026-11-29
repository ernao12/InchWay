package com.inchway.server.demo;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 演示时钟（FR-W11，规划 §7.1）：演示时间 = 基准时刻 + 真实流逝 × 倍速，可加速、向前跳、复位。
 * 只在 demo 配置下替换全局 {@link Clock}（ClockConfig）；业务代码、融合引擎、SQL 的 now 参数都从注入的时钟取时间，
 * 所以加速后衰减、状态跃迁、可信度曲线同步变快（铁律 2）。
 *
 * <p>改倍速时以当前演示时刻为新基准，时间连续不跳；只有“复位”会回到真实时间（加速期间产生的数据会落在“将来”，
 * 复位后最好重新准备演示数据）。线程安全。
 */
public final class DemoClock extends Clock {

    /** 最大倍速：1 秒 = 1 天。 */
    public static final long MAX_SPEED = 86_400;
    /** 一次最多向前跳 30 天。 */
    public static final Duration MAX_ADVANCE = Duration.ofDays(30);

    /** 真实时刻 realAnchor 时，演示时间是 demoAnchor；之后按 speed 倍流逝。 */
    private record State(Instant realAnchor, Instant demoAnchor, long speed) {
        Instant at(Instant realNow) {
            return demoAnchor.plus(Duration.between(realAnchor, realNow).multipliedBy(speed));
        }
    }

    private final Clock real;
    private final AtomicReference<State> state;
    private final ZoneId zone;

    public DemoClock(Clock real) {
        this(real, new AtomicReference<>(initial(Objects.requireNonNull(real, "real"))), ZoneOffset.UTC);
    }

    private DemoClock(Clock real, AtomicReference<State> state, ZoneId zone) {
        this.real = real;
        this.state = state;
        this.zone = zone;
    }

    private static State initial(Clock real) {
        Instant now = real.instant();
        return new State(now, now, 1);
    }

    @Override
    public Instant instant() {
        return state.get().at(real.instant());
    }

    @Override
    public ZoneId getZone() {
        return zone;
    }

    /** 换时区得到的时钟与原时钟共享同一个演示时间。 */
    @Override
    public Clock withZone(ZoneId zone) {
        return new DemoClock(real, state, Objects.requireNonNull(zone, "zone"));
    }

    public long speed() {
        return state.get().speed();
    }

    /** 演示时间比真实时间快了多少。 */
    public Duration offset() {
        Instant realNow = real.instant();
        return Duration.between(realNow, state.get().at(realNow));
    }

    /** 设置倍速（1–86400），从当前演示时刻起生效。 */
    public void setSpeed(long speed) {
        if (speed < 1 || speed > MAX_SPEED) {
            throw new IllegalArgumentException("倍速取 1–" + MAX_SPEED);
        }
        state.updateAndGet(s -> {
            Instant realNow = real.instant();
            return new State(realNow, s.at(realNow), speed);
        });
    }

    /** 向前跳一段时间（0–30 天），倍速不变。 */
    public void advance(Duration d) {
        Objects.requireNonNull(d, "d");
        if (d.isNegative() || d.compareTo(MAX_ADVANCE) > 0) {
            throw new IllegalArgumentException("一次只能向前跳 0–30 天");
        }
        state.updateAndGet(s -> {
            Instant realNow = real.instant();
            return new State(realNow, s.at(realNow).plus(d), s.speed());
        });
    }

    /** 复位：回到真实时间、倍速 ×1。 */
    public void reset() {
        state.set(initial(real));
    }
}
