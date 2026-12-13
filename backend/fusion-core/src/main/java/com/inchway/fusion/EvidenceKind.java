package com.inchway.fusion;

/**
 * 证据类型（规划 §6.2.2，对应 obstacle_evidence.kind）。
 */
public enum EvidenceKind {
    /** 带照片的上报。 */
    REPORT,
    /** 确认“还在”。 */
    CONFIRM,
    /** 否认“没了”。 */
    DENY,
    /** 人工复核通过。 */
    REVIEW_APPROVE,
    /** 人工复核驳回。 */
    REVIEW_REJECT,
    /** 工单验收通过。 */
    ORDER_RESOLVED;

    /** 是否由普通用户提供（需要 userId 和信誉，参与多样性折扣）。 */
    public boolean fromUser() {
        return this == REPORT || this == CONFIRM || this == DENY;
    }
}
