package com.inchway.server.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Python AI 服务（规划 §4.9 的主路径）：POST {base-url}/v1/recognize，multipart 表单。
 *
 * <p>接口契约（ai-service 按这个实现）：请求字段 {@code image}（文件）、{@code taxonomy}（JSON 数组：code、name、example）、
 * {@code prompt_version}；响应是 JSON，字段与提示词要求的输出相同（has_obstacle、confidence、type_code、severity、
 * description），另加 {@code provider}、{@code model}，以及打码图、pHash（W2 后半段接入）。
 */
public final class PythonAiAdapter implements AiRecognitionPort {

    private final RestClient http;
    private final String baseUrl;
    private final AiResultParser parser;
    private final ObjectMapper mapper;

    public PythonAiAdapter(String baseUrl, RestClient.Builder http, ObjectMapper mapper) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.http = http.build();
        this.parser = new AiResultParser(mapper);
        this.mapper = mapper;
    }

    @Override
    public RecognitionResult recognize(RecognitionRequest request) {
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        String filename = "image/png".equals(request.contentType()) ? "photo.png" : "photo.jpg";
        form.add("image", new ByteArrayResource(request.image()) {
            @Override
            public String getFilename() {
                return filename;
            }
        });
        try {
            form.add("taxonomy", mapper.writeValueAsString(request.taxonomy()));
        } catch (Exception e) {
            throw new AiUnavailableException("分类字典序列化失败", e);
        }
        form.add("prompt_version", PromptTemplate.VERSION);
        String response;
        try {
            response = http.post().uri(baseUrl + "/v1/recognize")
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(form)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientException e) {
            throw new AiUnavailableException("调用 Python AI 服务失败：" + e.getMessage(), e);
        }
        Set<String> codes = request.taxonomy().stream().map(RecognitionRequest.TypeOption::code)
                .collect(Collectors.toSet());
        RecognitionResult r = parser.parse(response, codes);
        String provider;
        String model;
        try {
            var root = mapper.readTree(response);
            provider = root.path("provider").asText("python");
            model = root.path("model").asText("unknown");
        } catch (Exception e) {
            provider = "python";
            model = "unknown";
        }
        return r.withSource(provider, model, PromptTemplate.VERSION);
    }
}
