package com.inchway.server.ai;

import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * AI 网关配置（规划 §4.9）。
 *
 * @param mode   mock：不调用大模型，本地演示用；python：只走 Python 服务；direct：Java 直连大模型；
 *               auto：Python 优先，失败或熔断时自动切直连
 * @param async  草稿创建后是否异步识别（测试里设为 false，同步执行）
 * @param python Python AI 服务
 * @param direct Java 直连的大模型平台
 * @param mock   模拟模式的固定结果
 */
@ConfigurationProperties("inchway.ai")
public record AiProperties(Mode mode, boolean async, Python python, Direct direct, Mock mock) {

    public enum Mode { MOCK, PYTHON, DIRECT, AUTO }

    /** @param baseUrl 服务地址，如 http://localhost:8000 */
    public record Python(String baseUrl, Duration timeout) {
    }

    /**
     * @param provider        默认使用的平台：qwen | glm | doubao
     * @param timeout         单次调用超时
     * @param providers       各平台的 OpenAI 兼容地址、密钥、模型
     * @param disableThinking 是否关掉深度思考（S5 实测：开着思考时千问一次要 28 秒且严重等级越界，关掉后 3–4 秒）；
     *                        不配时按关掉处理，遇到“始终思考”不支持关闭的模型时配成 false
     * @param backupProvider  auto 模式下 Python 服务失败后，Java 直连改用的备用平台（S5 定为 doubao）；
     *                        不配时与 provider 相同。换一家平台，默认平台整体出故障时识别也能继续
     */
    public record Direct(String provider, Duration timeout, Map<String, Provider> providers, Boolean disableThinking,
                         String backupProvider) {

        public boolean thinkingOff() {
            return disableThinking == null || disableThinking;
        }

        /** auto 模式兜底用的平台：配了备用平台就用备用平台，否则用默认平台。 */
        public String fallbackProvider() {
            return backupProvider == null || backupProvider.isBlank() ? provider : backupProvider.trim().toLowerCase();
        }
    }

    public record Provider(String baseUrl, String apiKey, String model) {

        public boolean configured() {
            return notBlank(baseUrl) && notBlank(apiKey) && notBlank(model);
        }

        private static boolean notBlank(String s) {
            return s != null && !s.isBlank();
        }
    }

    /**
     * @param typeCode     模拟识别出的类型
     * @param obstacleProb 模拟的“照片里有障碍”的概率
     * @param severity     模拟的严重等级
     */
    public record Mock(String typeCode, double obstacleProb, int severity) {
    }
}
