package com.inchway.server.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.HttpClient;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** 按 inchway.ai.mode 装配 AI 识别端口。 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AiProperties.class)
public class AiConfig {

    private static final Logger log = LoggerFactory.getLogger(AiConfig.class);

    @Bean
    public PromptTemplate promptTemplate() {
        return PromptTemplate.load();
    }

    @Bean
    public AiRecognitionPort aiRecognitionPort(AiProperties p, PromptTemplate prompt, ObjectMapper mapper) {
        AiRecognitionPort port = switch (p.mode()) {
            case MOCK -> new MockAiAdapter(p.mock());
            case PYTHON -> python(p, mapper);
            case DIRECT -> direct(p, prompt, mapper, p.direct().provider());
            case AUTO -> new AutoAiRouter(python(p, mapper), direct(p, prompt, mapper, p.direct().fallbackProvider()));
        };
        log.info("AI 网关模式：{}（直连平台：{}）", p.mode(),
                p.mode() == AiProperties.Mode.AUTO ? p.direct().fallbackProvider() : p.direct().provider());
        return port;
    }

    private static PythonAiAdapter python(AiProperties p, ObjectMapper mapper) {
        return new PythonAiAdapter(p.python().baseUrl(), http(p.python().timeout()), mapper);
    }

    private static DirectLlmAdapter direct(AiProperties p, PromptTemplate prompt, ObjectMapper mapper, String name) {
        return new DirectLlmAdapter(name, p.direct().providers().get(name), http(p.direct().timeout()), prompt, mapper,
                p.direct().thinkingOff());
    }

    private static RestClient.Builder http(Duration timeout) {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(timeout);
        return RestClient.builder().requestFactory(factory);
    }
}
