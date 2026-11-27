package com.inchway.fusion;

import java.time.Duration;
import java.util.Objects;

/**
 * 上报者信誉：Beta-Bernoulli 模型（规划 §6.2.5）。不可变，每次更新返回新对象。
 *
 * <p>以人工复核结论和工单验收结果作为“金标准”回写。惩罚不对称（驳回 β + 2），提高刷单成本。
 *
 * @param alpha 被证实的次数（含先验）
 * @param beta  被驳回的次数（含先验）
 */
public record Reputation(double alpha, double beta) {

    /** 先验 α₀ = 3、β₀ = 2：新用户信誉 0.6，略偏信任。 */
    public static final double ALPHA0 = 3;
    public static final double BETA0 = 2;

    /** 每周向先验收缩的比例，让信誉反映近期表现。 */
    public static final double WEEKLY_SHRINK = 0.02;

    private static final double WEEK_SECONDS = Duration.ofDays(7).getSeconds();

    public Reputation {
        if (!(alpha > 0 && beta > 0)) {
            throw new IllegalArgumentException("α、β 必须为正");
        }
    }

    public static Reputation newUser() {
        return new Reputation(ALPHA0, BETA0);
    }

    /** r_u = α / (α + β)。 */
    public double reliability() {
        return alpha / (alpha + beta);
    }

    /** 上报被复核或验收证实：α + 1。 */
    public Reputation reportConfirmed() {
        return new Reputation(alpha + 1, beta);
    }

    /** 上报被驳回：β + 2。 */
    public Reputation reportRejected() {
        return new Reputation(alpha, beta + 2);
    }

    /** 否认了后来被证实的事件：β + 1。 */
    public Reputation denialRefuted() {
        return new Reputation(alpha, beta + 1);
    }

    /** 遗忘：α、β 每周向先验收缩 2%。 */
    public Reputation shrink(Duration elapsed) {
        Objects.requireNonNull(elapsed, "elapsed");
        if (elapsed.isNegative()) {
            throw new IllegalArgumentException("时间间隔不能为负");
        }
        double weeks = (elapsed.getSeconds() + elapsed.getNano() / 1e9) / WEEK_SECONDS;
        double f = Math.pow(1 - WEEKLY_SHRINK, weeks);
        return new Reputation(ALPHA0 + (alpha - ALPHA0) * f, BETA0 + (beta - BETA0) * f);
    }
}
