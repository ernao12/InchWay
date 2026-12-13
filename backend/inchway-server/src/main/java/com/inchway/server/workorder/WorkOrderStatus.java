package com.inchway.server.workorder;

/** 工单状态（规划 §7.1 工单状态机）。超时不是状态，是按时限现算的标志。 */
public enum WorkOrderStatus {
    /** 待派单：事件生效且严重度 ≥ 3 时建单；没有责任区匹配时等运营手动派。 */
    TO_DISPATCH,
    /** 已派单，等处置单位接单。 */
    DISPATCHED,
    /** 处置单位已接单。 */
    ACCEPTED,
    /** 处置中。 */
    PROCESSING,
    /** 已上传整改照片，等验收。 */
    TO_VERIFY,
    /** 验收通过，办结。 */
    CLOSED,
    /** 事件失效或被驳回时自动取消。 */
    CANCELLED;

    public boolean isOpen() {
        return this != CLOSED && this != CANCELLED;
    }
}
