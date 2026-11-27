package com.inchway.server.obstacle;

import com.inchway.fusion.FusionEngine;
import com.inchway.fusion.ObstacleEvent;
import com.inchway.fusion.TickOutcome;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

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

    public TransitionScheduler(EventRepository events, FusionEngine engine, Clock clock) {
        this.events = events;
        this.engine = engine;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${inchway.fusion.tick-interval:60s}")
    public void tick() {
        Instant now = clock.instant();
        int changed = 0;
        for (EventRepository.EventRow row : events.findDueForTransition(now, 500)) {
            ObstacleEvent e = events.toDomain(row, engine.params().diversityWindow(), now);
            TickOutcome o = engine.tick(e);
            if (events.update(row, e, 0, row.severity()) && o.statusChanged()) {
                changed++;
            }
            // expectedEndReached 时应推送主动求证（§6.2.7），随 W3 的验证任务一起做
        }
        if (changed > 0) {
            log.info("状态跃迁：{} 个事件状态变化", changed);
        }
    }
}
