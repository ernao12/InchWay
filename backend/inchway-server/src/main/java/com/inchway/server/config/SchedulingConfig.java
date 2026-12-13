package com.inchway.server.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 定时任务（状态跃迁检查）。测试里关掉，避免和测试数据互相干扰。 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "inchway.fusion.scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig {
}
