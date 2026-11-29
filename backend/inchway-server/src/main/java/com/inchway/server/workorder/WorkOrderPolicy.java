package com.inchway.server.workorder;

import java.time.Duration;

/** 工单规则（规划 §7.1）：什么时候建单、处置时限多长。纯函数，便于单元测试。 */
public final class WorkOrderPolicy {

    /** 严重度 1–2 的事件不自动建单（进“建议整改清单”，由运营批量处理）。 */
    public static final int MIN_SEVERITY = 3;

    private WorkOrderPolicy() {
    }

    /** 处置时限：类型配置了 sla_hours 就用它，否则按严重度：5 级 24 小时、4 级 48 小时、其余 72 小时。 */
    public static Duration sla(Double typeSlaHours, int severity) {
        if (typeSlaHours != null && typeSlaHours > 0) {
            return Duration.ofSeconds(Math.round(typeSlaHours * 3600));
        }
        if (severity >= 5) {
            return Duration.ofHours(24);
        }
        if (severity == 4) {
            return Duration.ofHours(48);
        }
        return Duration.ofHours(72);
    }
}
