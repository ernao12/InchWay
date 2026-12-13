package com.inchway.fusion;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 可手动推进的时钟：仿真程序（fusion-sim）和单元测试用它驱动“虚拟时间”（AGENTS.md 铁律 2）。
 *
 * <p>时间只能前进不能倒退；{@link #withZone(ZoneId)} 得到的时钟与原时钟共享同一个时间。
 */
public final class VirtualClock extends Clock {

    private final AtomicReference<Instant> now;
    private final ZoneId zone;

    public VirtualClock(Instant start) {
        this(new AtomicReference<>(Objects.requireNonNull(start, "start")), ZoneOffset.UTC);
    }

    private VirtualClock(AtomicReference<Instant> now, ZoneId zone) {
        this.now = now;
        this.zone = zone;
    }

    /** 时间前进一段。 */
    public void advance(Duration d) {
        Objects.requireNonNull(d, "d");
        if (d.isNegative()) {
            throw new IllegalArgumentException("时间不能倒退");
        }
        now.updateAndGet(t -> t.plus(d));
    }

    /** 跳到某个时刻（不能早于当前时刻）。 */
    public void set(Instant t) {
        Objects.requireNonNull(t, "t");
        now.updateAndGet(current -> {
            if (t.isBefore(current)) {
                throw new IllegalArgumentException("时间不能倒退：" + t + " 早于 " + current);
            }
            return t;
        });
    }

    @Override
    public ZoneId getZone() {
        return zone;
    }

    @Override
    public Clock withZone(ZoneId newZone) {
        return new VirtualClock(now, Objects.requireNonNull(newZone, "zone"));
    }

    @Override
    public Instant instant() {
        return now.get();
    }
}
