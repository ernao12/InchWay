package com.inchway.server.stats;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 统计看板的 KPI 行（FR-W06，口径见规划 §7.3）。比例在分母为 0 时为 null，前端显示“—”。
 * 工单类指标（处置时长、及时率、未办结、超时）按数据范围统计：处置单位账号只统计本单位。
 */
@Schema(description = "统计看板 KPI 行")
public record KpiView(
        @Schema(description = "统计窗口（天）：初筛通过率、平均处置时长、整改及时率都按最近这么多天算") int days,
        @Schema(description = "生效中的障碍数（主数字）") long activeEvents,
        @Schema(description = "疑似（待确认）的障碍数") long pendingEvents,
        @Schema(description = "今天（北京时间）提交的上报数") long reportsToday,
        @Schema(description = "窗口内提交、且 AI 给出了结论的上报数（识别失败的不计）") long aiScreened,
        @Schema(description = "其中 AI 判断有障碍的") long aiPassed,
        @Schema(description = "AI 初筛通过率 = aiPassed / aiScreened", nullable = true) Double aiPassRate,
        @Schema(description = "窗口内办结（验收通过）的工单数") long ordersClosed,
        @Schema(description = "其中在时限内办结的") long ordersOnTime,
        @Schema(description = "整改及时率 = ordersOnTime / ordersClosed", nullable = true) Double onTimeRate,
        @Schema(description = "平均处置时长（小时）：窗口内办结的工单从建单到办结的平均时长", nullable = true)
        Double avgHandlingHours,
        @Schema(description = "未办结的工单数（不含已取消）") long ordersOpen,
        @Schema(description = "其中已超时的（督办对象）") long ordersOverdue,
        @Schema(description = "工单类指标只统计这个处置单位；null 表示全部单位", nullable = true) Long orgId) {
}
