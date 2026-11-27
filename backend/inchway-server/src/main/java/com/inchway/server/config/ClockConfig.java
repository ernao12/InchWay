package com.inchway.server.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 全局时钟。业务代码取时间只能注入这个 {@link Clock}，禁止直接调用 now()（AGENTS.md 铁律 2）。
 * 演示时钟（FR-W11，加速时间展示衰减过程）以后在这里替换。
 */
@Configuration(proxyBeanMethods = false)
public class ClockConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
