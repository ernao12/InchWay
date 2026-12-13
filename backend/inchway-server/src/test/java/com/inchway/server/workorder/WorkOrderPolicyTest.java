package com.inchway.server.workorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class WorkOrderPolicyTest {

    @Test
    @DisplayName("处置时限：类型配置优先，否则 5 级 24 小时、4 级 48 小时、3 级及以下 72 小时")
    void sla() {
        assertEquals(Duration.ofHours(24), WorkOrderPolicy.sla(null, 5));
        assertEquals(Duration.ofHours(48), WorkOrderPolicy.sla(null, 4));
        assertEquals(Duration.ofHours(72), WorkOrderPolicy.sla(null, 3));
        assertEquals(Duration.ofHours(2), WorkOrderPolicy.sla(2.0, 5), "共享单车类这种配了 2 小时的按类型");
        assertEquals(Duration.ofMinutes(90), WorkOrderPolicy.sla(1.5, 3));
    }

    @Test
    @DisplayName("状态机：只允许规划 §7.1 里的转换")
    void transitions() {
        assertTrue(WorkOrderAction.DISPATCH.allowedFrom(WorkOrderStatus.TO_DISPATCH));
        assertTrue(WorkOrderAction.RETURN.allowedFrom(WorkOrderStatus.DISPATCHED));
        assertTrue(WorkOrderAction.VERIFY_FAIL.allowedFrom(WorkOrderStatus.TO_VERIFY));
        assertEquals(WorkOrderStatus.PROCESSING, WorkOrderAction.VERIFY_FAIL.to());
        assertTrue(WorkOrderAction.CANCEL.allowedFrom(WorkOrderStatus.DISPATCHED));
        assertFalse(WorkOrderAction.CANCEL.allowedFrom(WorkOrderStatus.ACCEPTED), "已接单的不自动取消");
        assertFalse(WorkOrderAction.ACCEPT.allowedFrom(WorkOrderStatus.TO_DISPATCH), "没派单不能接单");
        assertFalse(WorkOrderAction.VERIFY_PASS.allowedFrom(WorkOrderStatus.PROCESSING), "没上传整改照片不能验收");
        for (WorkOrderStatus s : WorkOrderStatus.values()) {
            assertFalse(WorkOrderAction.CREATE.allowedFrom(s));
        }
        assertFalse(WorkOrderStatus.CLOSED.isOpen());
        assertTrue(WorkOrderStatus.TO_VERIFY.isOpen());
    }
}
