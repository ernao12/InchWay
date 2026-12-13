package com.inchway.server.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Java 直连大模型（规划 §4.9 的兜底路径）：调用 OpenAI 兼容的 /chat/completions，图片以 base64 data URL 传入。
 * 阿里云百炼、智谱、火山方舟都提供这个接口，切换平台只改地址、密钥和模型名。
 *
 * <p>不发送 response_format：各家对“图片 + JSON 模式”的支持不一致，统一靠提示词约束输出、{@link AiResultParser} 容错解析。
 *
 * <p>默认关掉深度思考（S5 实测，见 docs/spikes/S5-大模型接入.md）：百炼传 enable_thinking=false，智谱和方舟传
 * thinking.type=disabled。识别只要一个短 JSON，开着思考既慢又更容易不守格式。
 *
 * <p>平台返回错误时，异常信息只留 HTTP 状态码和平台的错误码：错误正文里可能有平台账号 ID 之类的信息，
 * 不能随异常进日志（D-07）。
 */
public final class DirectLlmAdapter implements AiRecognitionPort {

    /** 平台错误码的样子（如 SetLimitExceeded、1113）；不像的不写进异常信息。 */
    private static final Pattern SAFE_CODE = Pattern.compile("[A-Za-z][A-Za-z0-9_.-]{0,39}|\\d{1,6}");

    private final String providerName;
    private final AiProperties.Provider provider;
    private final RestClient http;
    private final PromptTemplate prompt;
    private final AiResultParser parser;
    private final ObjectMapper mapper;
    private final boolean thinkingOff;

    public DirectLlmAdapter(String providerName, AiProperties.Provider provider, RestClient.Builder http,
                            PromptTemplate prompt, ObjectMapper mapper) {
        this(providerName, provider, http, prompt, mapper, true);
    }

    public DirectLlmAdapter(String providerName, AiProperties.Provider provider, RestClient.Builder http,
                            PromptTemplate prompt, ObjectMapper mapper, boolean thinkingOff) {
        this.providerName = providerName;
        this.provider = provider;
        this.http = http.build();
        this.prompt = prompt;
        this.parser = new AiResultParser(mapper);
        this.mapper = mapper;
        this.thinkingOff = thinkingOff;
    }

    /** 各平台关掉深度思考的参数：百炼是 enable_thinking，智谱和方舟是 thinking.type。 */
    static Map<String, Object> thinkingOffParams(String providerName) {
        return "qwen".equals(providerName)
                ? Map.of("enable_thinking", false)
                : Map.of("thinking", Map.of("type", "disabled"));
    }

    @Override
    public RecognitionResult recognize(RecognitionRequest request) {
        if (provider == null || !provider.configured()) {
            throw new AiUnavailableException("直连模型 " + providerName + " 没有配置（地址、密钥、模型名）");
        }
        String dataUrl = "data:" + request.contentType() + ";base64,"
                + Base64.getEncoder().encodeToString(request.image());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", provider.model());
        body.put("temperature", 0.1);
        body.put("messages", List.of(
                Map.of("role", "system", "content", prompt.systemPrompt(request.taxonomy())),
                Map.of("role", "user", "content", List.of(
                        Map.of("type", "image_url", "image_url", Map.of("url", dataUrl)),
                        Map.of("type", "text", "text", "请判断这张照片，只输出 JSON。")))));
        if (thinkingOff) {
            body.putAll(thinkingOffParams(providerName));
        }
        String response;
        try {
            response = http.post()
                    .uri(trimSlash(provider.baseUrl()) + "/chat/completions")
                    .header("Authorization", "Bearer " + provider.apiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientResponseException e) {
            // 不带 cause：它的信息里有错误正文
            throw new AiUnavailableException("调用 " + providerName + " 失败：HTTP " + e.getStatusCode().value()
                    + errorCode(e.getResponseBodyAsString()));
        } catch (RestClientException e) {
            throw new AiUnavailableException("调用 " + providerName + " 失败：" + e.getMessage(), e);
        }
        String content;
        try {
            JsonNode root = mapper.readTree(response);
            content = root.at("/choices/0/message/content").asText(null);
        } catch (IOException e) {
            throw new AiUnavailableException(providerName + " 的响应不是合法 JSON", e);
        }
        Set<String> codes = request.taxonomy().stream().map(RecognitionRequest.TypeOption::code)
                .collect(Collectors.toSet());
        return parser.parse(content, codes).withSource(providerName, provider.model(), PromptTemplate.VERSION);
    }

    /** 从 OpenAI 兼容的错误正文 {"error": {"code": …}} 里取错误码，取不到或不像错误码时返回空串。 */
    String errorCode(String body) {
        try {
            JsonNode code = mapper.readTree(body).at("/error/code");
            String text = code.isValueNode() ? code.asText() : "";
            return SAFE_CODE.matcher(text).matches() ? "（" + text + "）" : "";
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }

    private static String trimSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
