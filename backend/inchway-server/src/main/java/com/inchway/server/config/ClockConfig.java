package com.inchway.server.config;

import com.inchway.server.demo.DemoClock;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 全局时钟。业务代码取时间只能注入这个 {@link Clock}，禁止直接调用 now()（AGENTS.md 铁律 2，ClockUsageTest 检查）。
 * {@code inchway.demo.clock-enabled=true}（环境变量 DEMO_CLOCK_ENABLED）时换成可加速的演示时钟（FR-W11），
 * 生产环境不要打开。
 */
@Configuration(proxyBeanMethods = false)
public class ClockConfig {

    @Bean
    public Clock clock(@Value("${inchway.demo.clock-enabled:false}") boolean demoClockEnabled) {
        return demoClockEnabled ? new DemoClock(Clock.systemUTC()) : Clock.systemUTC();
    }
}
