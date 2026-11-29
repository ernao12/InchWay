package com.inchway.server.workorder;

import java.util.EnumSet;
import java.util.Set;

/** 工单操作及其允许的状态转换（规划 §7.1 工单状态机）。 */
public enum WorkOrderAction {
    /** 建单。 */
    CREATE(EnumSet.noneOf(WorkOrderStatus.class), WorkOrderStatus.TO_DISPATCH),
    /** 派单（按责任区自动派，或运营手动派）。 */
    DISPATCH(EnumSet.of(WorkOrderStatus.TO_DISPATCH), WorkOrderStatus.DISPATCHED),
    /** 退回：不是本单位的职责。 */
    RETURN(EnumSet.of(WorkOrderStatus.DISPATCHED), WorkOrderStatus.TO_DISPATCH),
    /** 接单。 */
    ACCEPT(EnumSet.of(WorkOrderStatus.DISPATCHED), WorkOrderStatus.ACCEPTED),
    /** 开始处置。 */
    START(EnumSet.of(WorkOrderStatus.ACCEPTED), WorkOrderStatus.PROCESSING),
    /** 上传整改照片。 */
    RECTIFY(EnumSet.of(WorkOrderStatus.PROCESSING), WorkOrderStatus.TO_VERIFY),
    /** 验收通过。 */
    VERIFY_PASS(EnumSet.of(WorkOrderStatus.TO_VERIFY), WorkOrderStatus.CLOSED),
    /** 验收不通过，回到处置中。 */
    VERIFY_FAIL(EnumSet.of(WorkOrderStatus.TO_VERIFY), WorkOrderStatus.PROCESSING),
    /** 事件失效或被驳回时自动取消（只取消还没接单的）。 */
    CANCEL(EnumSet.of(WorkOrderStatus.TO_DISPATCH, WorkOrderStatus.DISPATCHED), WorkOrderStatus.CANCELLED);

    private final Set<WorkOrderStatus> from;
    private final WorkOrderStatus to;

    WorkOrderAction(Set<WorkOrderStatus> from, WorkOrderStatus to) {
        this.from = from;
        this.to = to;
    }

    public WorkOrderStatus to() {
        return to;
    }

    public boolean allowedFrom(WorkOrderStatus status) {
        return from.contains(status);
    }
}
