package com.inchway.fusion;

import java.util.Objects;

/**
 * 一条待融合的证据（规划 §6.2.2）。
 *
 * @param kind        证据类型
 * @param userId      提供证据的用户；复核、验收类证据为 null
 * @param reliability 当时的用户信誉 r_u，取值 [0, 1]；复核、验收类证据不使用，固定为 0
 * @param aiProb      校准后的 AI 概率 a，只有上报使用，其余为 null
 */
public record Evidence(EvidenceKind kind, Long userId, double reliability, Double aiProb) {

    public Evidence {
        Objects.requireNonNull(kind, "kind");
        if (kind.fromUser()) {
            Objects.requireNonNull(userId, "用户证据必须带 userId");
            checkProbability(reliability, "reliability");
        }
        if (kind == EvidenceKind.REPORT) {
            Objects.requireNonNull(aiProb, "上报必须带 AI 概率");
            checkProbability(aiProb, "aiProb");
        }
    }

    /** 带照片的上报。 */
    public static Evidence report(long userId, double reliability, double aiProb) {
        return new Evidence(EvidenceKind.REPORT, userId, reliability, aiProb);
    }

    /** 确认“还在”。 */
    public static Evidence confirm(long userId, double reliability) {
        return new Evidence(EvidenceKind.CONFIRM, userId, reliability, null);
    }

    /** 否认“没了”。 */
    public static Evidence deny(long userId, double reliability) {
        return new Evidence(EvidenceKind.DENY, userId, reliability, null);
    }

    /** 人工复核通过。 */
    public static Evidence reviewApprove() {
        return new Evidence(EvidenceKind.REVIEW_APPROVE, null, 0, null);
    }

    /** 人工复核驳回。 */
    public static Evidence reviewReject() {
        return new Evidence(EvidenceKind.REVIEW_REJECT, null, 0, null);
    }

    /** 工单验收通过。 */
    public static Evidence orderResolved() {
        return new Evidence(EvidenceKind.ORDER_RESOLVED, null, 0, null);
    }

    private static void checkProbability(double p, String name) {
        if (Double.isNaN(p) || p < 0 || p > 1) {
            throw new IllegalArgumentException(name + " 必须在 [0, 1] 内：" + p);
        }
    }
}
