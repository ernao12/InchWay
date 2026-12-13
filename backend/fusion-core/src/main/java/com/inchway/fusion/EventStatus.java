package com.inchway.fusion;

/**
 * 障碍事件状态（规划 §6.2.4 迟滞状态机）。
 */
public enum EventStatus {
    /** 疑似：只做软惩罚，严重度 ≥ 4 时播报“待确认”。 */
    PENDING,
    /** 生效：可硬阻断，正常播报。 */
    ACTIVE,
    /** 失效：可信度衰减到失效阈值以下。 */
    EXPIRED,
    /** 人工复核驳回。 */
    REJECTED,
    /** 工单验收通过。 */
    RESOLVED;

    /** 是否还“活着”，即仍参与融合、路由和预警。 */
    public boolean isLive() {
        return this == PENDING || this == ACTIVE;
    }
}
