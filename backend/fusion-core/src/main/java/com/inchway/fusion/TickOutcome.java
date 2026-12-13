package com.inchway.fusion;

/**
 * 一次定时检查（{@link FusionEngine#tick(ObstacleEvent)}）的结果。
 *
 * @param statusChanged      状态是否发生了变化（需要刷新路网惩罚、通知前端）
 * @param expectedEndReached 是否刚到预计结束时间（需要推送主动求证，规划 §6.2.7）
 * @param status             检查后的状态
 */
public record TickOutcome(boolean statusChanged, boolean expectedEndReached, EventStatus status) {

    static TickOutcome nothing(EventStatus status) {
        return new TickOutcome(false, false, status);
    }
}
