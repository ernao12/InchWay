package com.inchway.server.ai;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 自动路由（规划 §4.9）：熔断器包住 Python 主路径，失败或熔断打开时改走 Java 直连；两条都失败就抛异常，
 * 由调用方把草稿标为 AI_FAILED。熔断打开后 30 秒内不再尝试 Python，直接走直连。
 */
public final class AutoAiRouter implements AiRecognitionPort {

    private static final Logger log = LoggerFactory.getLogger(AutoAiRouter.class);

    private final AiRecognitionPort primary;
    private final AiRecognitionPort fallback;
    private final CircuitBreaker breaker;

    public AutoAiRouter(AiRecognitionPort primary, AiRecognitionPort fallback) {
        this(primary, fallback, CircuitBreakerConfig.custom()
                .slidingWindowSize(5)
                .minimumNumberOfCalls(3)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofSeconds(30))
                .build());
    }

    AutoAiRouter(AiRecognitionPort primary, AiRecognitionPort fallback, CircuitBreakerConfig config) {
        this.primary = primary;
        this.fallback = fallback;
        this.breaker = CircuitBreaker.of("python-ai", config);
    }

    @Override
    public RecognitionResult recognize(RecognitionRequest request) {
        try {
            return breaker.executeSupplier(() -> primary.recognize(request));
        } catch (RuntimeException primaryFailure) {
            log.warn("Python AI 服务不可用（熔断器 {}），改走直连：{}", breaker.getState(), primaryFailure.getMessage());
            try {
                return fallback.recognize(request);
            } catch (RuntimeException fallbackFailure) {
                fallbackFailure.addSuppressed(primaryFailure);
                throw new AiUnavailableException("两条 AI 路径都失败：" + fallbackFailure.getMessage(), fallbackFailure);
            }
        }
    }

    CircuitBreaker.State breakerState() {
        return breaker.getState();
    }
}
