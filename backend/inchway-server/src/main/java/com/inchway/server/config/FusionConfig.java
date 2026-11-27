package com.inchway.server.config;

import com.inchway.fusion.FusionEngine;
import com.inchway.fusion.FusionParams;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 可信度融合引擎（fusion-core）接入 Spring；参数以后从 Web 端在线配置（FR-W09）。 */
@Configuration(proxyBeanMethods = false)
public class FusionConfig {

    @Bean
    public FusionParams fusionParams() {
        return FusionParams.defaults();
    }

    @Bean
    public FusionEngine fusionEngine(FusionParams params, Clock clock) {
        return new FusionEngine(params, clock);
    }
}
