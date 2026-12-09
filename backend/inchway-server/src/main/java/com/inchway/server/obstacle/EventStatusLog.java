package com.inchway.server.obstacle;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 记下事件的每次状态变化，给上报的状态时间线用（FR-U04）。
 * 证据引起的变化（融合、复核、工单验收）和定时任务按衰减判定的变化都会发布 {@link EventUpdated}，
 * 在这里统一记，和状态变化在同一个事务里成败；时刻取注入的时钟（演示时钟加速时随之变化）。
 * 排在其他监听方（自动建单、取消工单）前面执行，时间线上状态变化才会排在它引起的工单变化之前。
 */
@Component
public class EventStatusLog {

    private final JdbcClient jdbc;
    private final Clock clock;

    public EventStatusLog(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @EventListener
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public void onEventUpdated(EventUpdated u) {
        if (u.from() == u.to()) {
            return;
        }
        jdbc.sql("""
                        INSERT INTO obstacle_event_status_log (event_id, from_status, to_status, created_at)
                        VALUES (:eventId, :from, :to, :at)
                        """)
                .param("eventId", u.eventId())
                .param("from", u.from() == null ? null : u.from().name())
                .param("to", u.to().name())
                .param("at", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .update();
    }
}
