package com.inchway.server.review;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** 复核规则：什么时候进队列（规划 §4.8(a)），队列怎么排（§7.3）。纯函数，便于单元测试。 */
public final class ReviewPolicy {

    public static final int HIGH_SEVERITY = 4;
    public static final double UNCERTAIN_MIN = 0.5;
    public static final double UNCERTAIN_MAX = 0.75;
    public static final double LOW_REPUTATION = 0.4;

    private ReviewPolicy() {
    }

    /** AI 识别失败的上报一律复核，另外记下其他命中的条件。 */
    public static List<ReviewReason> forAiFailed(int severity, double reliability) {
        List<ReviewReason> reasons = new ArrayList<>();
        reasons.add(ReviewReason.AI_FAILED);
        if (severity >= HIGH_SEVERITY) {
            reasons.add(ReviewReason.HIGH_SEVERITY);
        }
        if (reliability < LOW_REPUTATION) {
            reasons.add(ReviewReason.LOW_REPUTATION);
        }
        return reasons;
    }

    /**
     * 已融合的上报是否要复核；返回空列表表示不需要。
     *
     * @param severity     用户确认的严重等级
     * @param credibility  融合后事件的可信度
     * @param reliability  上报者信誉
     * @param aiTypeCode   AI 建议的类型（识别失败时为 null）
     * @param userTypeCode 用户提交的类型
     */
    public static List<ReviewReason> afterFusion(int severity, double credibility, double reliability,
                                                 String aiTypeCode, String userTypeCode) {
        List<ReviewReason> reasons = new ArrayList<>();
        if (severity >= HIGH_SEVERITY) {
            reasons.add(ReviewReason.HIGH_SEVERITY);
        }
        if (credibility >= UNCERTAIN_MIN && credibility <= UNCERTAIN_MAX) {
            reasons.add(ReviewReason.UNCERTAIN);
        }
        if (reliability < LOW_REPUTATION) {
            reasons.add(ReviewReason.LOW_REPUTATION);
        }
        if (aiTypeCode != null && !aiTypeCode.equals(userTypeCode)) {
            reasons.add(ReviewReason.TYPE_CHANGED);
        }
        return reasons;
    }

    /**
     * 复核优先级 = 严重度 × 不确定性 × 等待时长（§7.3）。
     * 不确定性 = 1 − |2P − 1|，P = 0.5 时最大；还没融合的上报（没有 P）按最大计。等待时长按 1 + 小时数，
     * 刚进来的任务也有基础分，等得越久越靠前。
     */
    public static double priority(int severity, Double credibility, Duration waiting) {
        double uncertainty = credibility == null ? 1.0 : 1 - Math.abs(2 * credibility - 1);
        double hours = Math.max(0, waiting.toSeconds()) / 3600.0;
        return severity * uncertainty * (1 + hours);
    }
}
