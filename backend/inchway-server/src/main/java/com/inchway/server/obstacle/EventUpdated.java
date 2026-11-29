package com.inchway.server.obstacle;

import com.inchway.fusion.EventStatus;

/**
 * 事件融合了新证据或状态变化后发布的通知（Spring 应用事件，在发布方的事务里同步处理）。
 * 工单模块据此建单、取消，融合模块不用知道工单的存在。
 *
 * @param eventId  事件
 * @param from     之前的状态；新建的事件为 null
 * @param to       现在的状态
 * @param severity 现在的严重等级
 * @param typeCode 类型
 */
public record EventUpdated(long eventId, EventStatus from, EventStatus to, int severity, String typeCode) {
}
