package com.inchway.fusion;

import java.time.Duration;
import java.util.Objects;

/**
 * 障碍类型的融合参数，来自分类表（规划 §3.3）和 obstacle_type 表。
 *
 * @param code     类型编码，如 A01
 * @param halfLife 半衰期：没有新证据时，信念向先验衰减一半所需的时间；null 表示永久类型，不衰减
 * @param prior    类型先验 π；必须低于失效阈值，保证没有新证据时事件最终会失效
 */
public record TypeParams(String code, Duration halfLife, double prior) {

    /** 默认类型先验（规划 §6.2.8）。 */
    public static final double DEFAULT_PRIOR = 0.3;

    public TypeParams {
        Objects.requireNonNull(code, "code");
        if (halfLife != null && (halfLife.isZero() || halfLife.isNegative())) {
            throw new IllegalArgumentException("半衰期必须为正：" + code);
        }
        if (!(prior > 0 && prior < 1)) {
            throw new IllegalArgumentException("先验必须在 (0, 1) 内：" + code + " = " + prior);
        }
    }

    /** 有半衰期、使用默认先验的类型。 */
    public static TypeParams of(String code, Duration halfLife) {
        return new TypeParams(code, Objects.requireNonNull(halfLife, "halfLife"), DEFAULT_PRIOR);
    }

    /** 永久类型（如 A03 盲道中断）：不衰减，只能通过多人否认、复核驳回或工单验收关闭。 */
    public static TypeParams permanent(String code) {
        return new TypeParams(code, null, DEFAULT_PRIOR);
    }

    public boolean isPermanent() {
        return halfLife == null;
    }
}
