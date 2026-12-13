package com.inchway.server.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Base64;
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
 * description），另加 {@code provider}、{@code model}、{@code redacted_image}（打码后的 JPEG，base64）、
 * {@code phash}（16 位十六进制）。后两项存进对象存储和 report_media，供复核工作台默认显示打码图、查相似图片。
 */
public final class PythonAiAdapter implements AiRecognitionPort {

    /** 打码图大小上限：服务端已缩到最长边 1280，正常不到 1 MB。 */
    static final int MAX_REDACTED_BYTES = 5 * 1024 * 1024;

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
        PhotoArtifacts photo = null;
        try {
            JsonNode root = mapper.readTree(response);
            provider = root.path("provider").asText("python");
            model = root.path("model").asText("unknown");
            photo = photoArtifacts(root);
        } catch (Exception e) {
            provider = "python";
            model = "unknown";
        }
        return r.withSource(provider, model, PromptTemplate.VERSION).withPhoto(photo);
    }

    /** 打码图和 pHash 是附带产出，缺了或格式不对都不影响识别结果。 */
    static PhotoArtifacts photoArtifacts(JsonNode root) {
        byte[] jpeg = null;
        String encoded = root.path("redacted_image").asText("");
        if (!encoded.isEmpty()) {
            try {
                byte[] decoded = Base64.getDecoder().decode(encoded);
                if (decoded.length > 0 && decoded.length <= MAX_REDACTED_BYTES) {
                    jpeg = decoded;
                }
            } catch (IllegalArgumentException e) {
                // 不是合法的 base64，当作没有打码图
            }
        }
        String hex = root.path("phash").asText("");
        Long hash = hex.matches("[0-9a-fA-F]{16}") ? Long.parseUnsignedLong(hex, 16) : null;
        return jpeg == null && hash == null ? null : new PhotoArtifacts(jpeg, hash);
    }
}
