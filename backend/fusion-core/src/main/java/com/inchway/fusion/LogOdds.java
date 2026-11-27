package com.inchway.fusion;

/**
 * 对数几率工具。
 *
 * <p>概率先截断到 (ε, 1 − ε) 再取 logit，避免 0 和 1 算出无穷大。
 */
public final class LogOdds {

    /** 截断用的极小量。 */
    static final double EPSILON = 1e-9;

    private LogOdds() {
    }

    /** logit p = ln[p / (1 − p)]。 */
    public static double logit(double p) {
        if (Double.isNaN(p) || p < 0 || p > 1) {
            throw new IllegalArgumentException("概率必须在 [0, 1] 内：" + p);
        }
        double q = Math.min(Math.max(p, EPSILON), 1 - EPSILON);
        return Math.log(q / (1 - q));
    }

    /** logit 的反函数，分正负两支计算，避免大数溢出。 */
    public static double sigmoid(double logOdds) {
        if (logOdds >= 0) {
            return 1 / (1 + Math.exp(-logOdds));
        }
        double z = Math.exp(logOdds);
        return z / (1 + z);
    }
}
