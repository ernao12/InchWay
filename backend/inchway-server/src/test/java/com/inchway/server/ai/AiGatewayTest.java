package com.inchway.server.ai;

import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** AI 网关（规划 §4.9）的单元测试：不连真实大模型。 */
class AiGatewayTest {

    private static final List<RecognitionRequest.TypeOption> TAXONOMY = List.of(
            new RecognitionRequest.TypeOption("A01", "盲道被车辆占压", "共享单车、电动车停在盲道上"),
            new RecognitionRequest.TypeOption("E99", "其他（需人工判定）", "—"));
    private static final RecognitionRequest REQUEST = new RecognitionRequest(new byte[] {1, 2, 3}, "image/png", TAXONOMY);
    private static final Set<String> CODES = Set.of("A01", "E99");

    private final ObjectMapper mapper = new ObjectMapper();
    private final AiResultParser parser = new AiResultParser(mapper);

    @Test
    @DisplayName("解析：容忍代码块和前后的说明文字，类型不在字典里时归为 E99，数值越界时截断")
    void parserIsTolerant() {
        RecognitionResult r = parser.parse("好的，结果如下：\n```json\n{\"has_obstacle\": true, \"confidence\": 1.7,"
                + " \"type_code\": \"a01\", \"severity\": 9, \"description\": \"单车压盲道\"}\n```", CODES);
        assertEquals("A01", r.typeCode());
        assertEquals(1.0, r.obstacleProb(), 1e-12);
        assertEquals(5, r.severity());

        RecognitionResult unknown = parser.parse("{\"has_obstacle\": true, \"confidence\": 0.6, \"type_code\": \"Z42\"}", CODES);
        assertEquals("E99", unknown.typeCode());
    }

    @Test
    @DisplayName("解析：模型判断没有障碍时，“有障碍的概率”取 1 − confidence")
    void noObstacleInvertsConfidence() {
        RecognitionResult r = parser.parse("{\"has_obstacle\": false, \"confidence\": 0.9, \"type_code\": \"E99\"}", CODES);
        assertFalse(r.obstaclePresent());
        assertEquals(0.1, r.obstacleProb(), 1e-12);
    }

    @Test
    @DisplayName("解析：没有 JSON 时报 AI 不可用")
    void parserRejectsGarbage() {
        assertThrows(AiUnavailableException.class, () -> parser.parse("我看不清这张图", CODES));
        assertThrows(AiUnavailableException.class, () -> parser.parse("", CODES));
    }

    @Test
    @DisplayName("直连：按 OpenAI 兼容格式发送图片和提示词，带密钥和模型名，解析返回的内容")
    void directAdapterCallsCompatibleApi() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        String reply = """
                {"choices":[{"message":{"role":"assistant","content":"```json\\n{\\"has_obstacle\\": true, \\"confidence\\": 0.9, \\"type_code\\": \\"A01\\", \\"severity\\": 3, \\"description\\": \\"两辆共享单车停在盲道上\\"}\\n```"}}]}
                """;
        server.expect(requestTo("https://llm.example/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer test-key"))
                .andExpect(jsonPath("$.model").value("vision-x"))
                .andExpect(jsonPath("$.messages[0].role").value("system"))
                .andExpect(jsonPath("$.messages[1].content[0].image_url.url", startsWith("data:image/png;base64,")))
                .andRespond(withSuccess(reply, MediaType.APPLICATION_JSON));

        DirectLlmAdapter adapter = new DirectLlmAdapter("glm",
                new AiProperties.Provider("https://llm.example/v1/", "test-key", "vision-x"),
                builder, PromptTemplate.load(), mapper);
        RecognitionResult r = adapter.recognize(REQUEST);

        assertEquals("A01", r.typeCode());
        assertEquals(0.9, r.obstacleProb(), 1e-12);
        assertEquals("glm", r.provider());
        assertEquals("vision-x", r.model());
        assertEquals(PromptTemplate.VERSION, r.promptVersion());
        server.verify();
    }

    @Test
    @DisplayName("直连：默认关掉深度思考，千问传 enable_thinking=false，其他平台传 thinking.type=disabled；配置成不关时不传")
    void directAdapterTurnsThinkingOff() {
        String reply = """
                {"choices":[{"message":{"content":"{\\"has_obstacle\\": false, \\"confidence\\": 0.8, \\"type_code\\": \\"E99\\", \\"severity\\": 1, \\"description\\": \\"无障碍\\"}"}}]}
                """;
        AiProperties.Provider p = new AiProperties.Provider("https://llm.example/v1", "k", "m");

        RestClient.Builder qwenHttp = RestClient.builder();
        MockRestServiceServer qwen = MockRestServiceServer.bindTo(qwenHttp).build();
        qwen.expect(requestTo("https://llm.example/v1/chat/completions"))
                .andExpect(jsonPath("$.enable_thinking").value(false))
                .andExpect(jsonPath("$.thinking").doesNotExist())
                .andRespond(withSuccess(reply, MediaType.APPLICATION_JSON));
        new DirectLlmAdapter("qwen", p, qwenHttp, PromptTemplate.load(), mapper).recognize(REQUEST);
        qwen.verify();

        RestClient.Builder glmHttp = RestClient.builder();
        MockRestServiceServer glm = MockRestServiceServer.bindTo(glmHttp).build();
        glm.expect(requestTo("https://llm.example/v1/chat/completions"))
                .andExpect(jsonPath("$.thinking.type").value("disabled"))
                .andExpect(jsonPath("$.enable_thinking").doesNotExist())
                .andRespond(withSuccess(reply, MediaType.APPLICATION_JSON));
        new DirectLlmAdapter("glm", p, glmHttp, PromptTemplate.load(), mapper).recognize(REQUEST);
        glm.verify();

        RestClient.Builder keepHttp = RestClient.builder();
        MockRestServiceServer keep = MockRestServiceServer.bindTo(keepHttp).build();
        keep.expect(requestTo("https://llm.example/v1/chat/completions"))
                .andExpect(jsonPath("$.thinking").doesNotExist())
                .andExpect(jsonPath("$.enable_thinking").doesNotExist())
                .andRespond(withSuccess(reply, MediaType.APPLICATION_JSON));
        new DirectLlmAdapter("doubao", p, keepHttp, PromptTemplate.load(), mapper, false).recognize(REQUEST);
        keep.verify();
    }

    @Test
    @DisplayName("auto 模式兜底的平台：配了备用平台用备用平台（不区分大小写），没配时用默认平台")
    void fallbackProvider() {
        assertEquals("doubao", new AiProperties.Direct("qwen", null, java.util.Map.of(), null, " Doubao ").fallbackProvider());
        assertEquals("qwen", new AiProperties.Direct("qwen", null, java.util.Map.of(), null, "").fallbackProvider());
        assertEquals("qwen", new AiProperties.Direct("qwen", null, java.util.Map.of(), null, null).fallbackProvider());
    }

    @Test
    @DisplayName("直连：没配置密钥立即失败；服务端报错转成 AI 不可用")
    void directAdapterFailures() {
        DirectLlmAdapter unconfigured = new DirectLlmAdapter("qwen",
                new AiProperties.Provider("https://llm.example/v1", "", "vision-x"),
                RestClient.builder(), PromptTemplate.load(), mapper);
        assertThrows(AiUnavailableException.class, () -> unconfigured.recognize(REQUEST));

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://llm.example/v1/chat/completions")).andRespond(withServerError());
        DirectLlmAdapter failing = new DirectLlmAdapter("doubao",
                new AiProperties.Provider("https://llm.example/v1", "k", "m"), builder, PromptTemplate.load(), mapper);
        assertThrows(AiUnavailableException.class, () -> failing.recognize(REQUEST));
    }

    @Test
    @DisplayName("直连：平台报错时异常信息只留状态码和错误码，不带错误正文（D-07）")
    void directAdapterDropsUpstreamErrorBody() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        // 账号 ID 是编的
        server.expect(requestTo("https://llm.example/v1/chat/completions")).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":{\"code\":\"SetLimitExceeded\",\"message\":\"Your account [1234567890] has reached the limit\"}}"));
        DirectLlmAdapter adapter = new DirectLlmAdapter("doubao",
                new AiProperties.Provider("https://llm.example/v1", "k", "m"), builder, PromptTemplate.load(), mapper);
        AiUnavailableException e = assertThrows(AiUnavailableException.class, () -> adapter.recognize(REQUEST));
        assertEquals("调用 doubao 失败：HTTP 429（SetLimitExceeded）", e.getMessage());
        assertNull(e.getCause());

        assertEquals("（1113）", adapter.errorCode("{\"error\":{\"code\":\"1113\",\"message\":\"余额不足\"}}"));
        assertEquals("", adapter.errorCode("{\"error\":{\"code\":\"account 1234567890\"}}"));
        assertEquals("", adapter.errorCode("<html>502 Bad Gateway</html>"));
        assertEquals("", adapter.errorCode(""));
    }

    @Test
    @DisplayName("提示词注入分类字典")
    void promptListsTaxonomy() {
        String prompt = PromptTemplate.load().systemPrompt(TAXONOMY);
        assertTrue(prompt.contains("- A01 盲道被车辆占压（例：共享单车、电动车停在盲道上）"));
        assertTrue(prompt.contains("- E99 其他（需人工判定）\n") || prompt.contains("- E99 其他（需人工判定）"));
        assertFalse(prompt.contains("{{TYPES}}"));
    }

    @Test
    @DisplayName("自动路由：Python 失败走直连；连续失败后熔断，之后不再尝试 Python；两条都失败时报错")
    void autoRouterFallsBackAndOpensBreaker() {
        AtomicInteger pythonCalls = new AtomicInteger();
        AiRecognitionPort python = req -> {
            pythonCalls.incrementAndGet();
            throw new AiUnavailableException("python down");
        };
        RecognitionResult directResult = new RecognitionResult(true, 0.7, "A01", 3, "", "qwen", "m", "v1");
        AutoAiRouter router = new AutoAiRouter(python, req -> directResult, CircuitBreakerConfig.custom()
                .slidingWindowSize(2).minimumNumberOfCalls(2).failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofMinutes(1)).build());

        assertEquals("qwen", router.recognize(REQUEST).provider());
        assertEquals("qwen", router.recognize(REQUEST).provider());
        assertEquals(CircuitBreaker.State.OPEN, router.breakerState());
        router.recognize(REQUEST);
        assertEquals(2, pythonCalls.get(), "熔断打开后不再调用 Python");

        AutoAiRouter bothDown = new AutoAiRouter(python, req -> {
            throw new AiUnavailableException("direct down");
        });
        assertThrows(AiUnavailableException.class, () -> bothDown.recognize(REQUEST));
    }

    @Test
    @DisplayName("模拟模式：固定结果，来源标为 mock")
    void mockAdapter() {
        RecognitionResult r = new MockAiAdapter(new AiProperties.Mock("E99", 0.8, 2)).recognize(REQUEST);
        assertEquals("mock", r.provider());
        assertEquals(0.8, r.obstacleProb(), 1e-12);
    }
}
