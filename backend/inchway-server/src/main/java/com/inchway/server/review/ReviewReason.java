package com.inchway.server.review;

/** 进入复核队列的原因（规划 §4.8(a)，满足任一即进入）。 */
public enum ReviewReason {
    /** AI 识别失败：审核通过前不参与融合（规划 v1.14）。 */
    AI_FAILED,
    /** 严重度 ≥ 4。 */
    HIGH_SEVERITY,
    /** 融合后可信度在 0.5–0.75 之间，机器拿不准。 */
    UNCERTAIN,
    /** 上报者信誉 < 0.4。 */
    LOW_REPUTATION,
    /** 用户改了 AI 判定的类型。 */
    TYPE_CHANGED
}
