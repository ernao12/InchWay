package com.inchway.server.help;

import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 求助广播的定时检查（规划 §7.1 定时任务）：每 5 秒处理广播满 60 秒的求助。和状态跃迁检查共用开关。 */
@Component
@ConditionalOnProperty(name = "inchway.fusion.scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class HelpScheduler {

    private static final Logger log = LoggerFactory.getLogger(HelpScheduler.class);

    private final HelpService help;
    private final Clock clock;

    public HelpScheduler(HelpService help, Clock clock) {
        this.help = help;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${inchway.help.check-interval:5s}")
    public void check() {
        try {
            int n = help.escalateDue(clock.instant());
            if (n > 0) {
                log.info("扩大范围或结束广播的求助：{} 条", n);
            }
        } catch (RuntimeException e) {
            log.warn("求助广播检查失败：{}", e.getMessage());
        }
    }
}
