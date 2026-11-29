package com.inchway.server.obstacle;

import com.inchway.fusion.EventStatus;
import com.inchway.fusion.FusionEngine;
import com.inchway.fusion.ObstacleEvent;
import com.inchway.fusion.TickOutcome;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 状态跃迁定时任务（规划 §6.2.6）：每分钟取 next_transition_at 已到的活事件，交给引擎检查（衰减到阈值以下就降级或失效）。
 * 走部分索引，不扫全表。并发冲突的事件跳过，下一轮再处理。测试里用 inchway.fusion.scheduler-enabled=false 关掉。
 */
@Component
@ConditionalOnProperty(name = "inchway.fusion.scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class TransitionScheduler {

    private static final Logger log = LoggerFactory.getLogger(TransitionScheduler.class);

    private final EventRepository events;
    private final FusionEngine engine;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final ApplicationEventPublisher publisher;

    public TransitionScheduler(EventRepository events, FusionEngine engine, Clock clock, TransactionTemplate tx,
                               ApplicationEventPublisher publisher) {
        this.events = events;
        this.engine = engine;
        this.clock = clock;
        this.tx = tx;
        this.publisher = publisher;
    }

    @Scheduled(fixedDelayString = "${inchway.fusion.tick-interval:60s}")
    public void tick() {
        Instant now = clock.instant();
        int changed = 0;
        for (EventRepository.EventRow row : events.findDueForTransition(now, 500)) {
            try {
                // 每个事件一个事务：状态变化和工单取消（EventUpdated 的监听方）一起成败
                Boolean statusChanged = tx.execute(status -> {
                    ObstacleEvent e = events.toDomain(row, engine.params().diversityWindow(), now);
                    EventStatus before = e.status();
                    TickOutcome o = engine.tick(e);
                    if (!events.update(row, e, 0, row.severity()) || !o.statusChanged()) {
                        return false;
                    }
                    publisher.publishEvent(new EventUpdated(row.id(), before, o.status(), row.severity(),
                            row.typeCode()));
                    return true;
                });
                if (Boolean.TRUE.equals(statusChanged)) {
                    changed++;
                }
            } catch (RuntimeException ex) {
                log.warn("事件 {} 的状态检查失败，下一轮再试：{}", row.id(), ex.getMessage());
            }
            // expectedEndReached 时应推送主动求证（§6.2.7），随验证任务一起做
        }
        if (changed > 0) {
            log.info("状态跃迁：{} 个事件状态变化", changed);
        }
    }
}
