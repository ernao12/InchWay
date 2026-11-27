package com.inchway.server.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Locale;
import java.util.Set;

/**
 * 把模型输出解析成 {@link RecognitionResult}，容忍常见的不规范：外面包了 ```json 代码块、前后多了说明文字、
 * 数值越界、类型编码不在字典里。实在解析不出 JSON 时抛 {@link AiUnavailableException}。
 */
public final class AiResultParser {

    private final ObjectMapper mapper;

    public AiResultParser(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public RecognitionResult parse(String content, Set<String> validCodes) {
        if (content == null || content.isBlank()) {
            throw new AiUnavailableException("模型没有返回内容");
        }
        int start = content.indexOf('{');
        int end = content.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new AiUnavailableException("模型输出里没有 JSON 对象");
        }
        JsonNode n;
        try {
            n = mapper.readTree(content.substring(start, end + 1));
        } catch (IOException e) {
            throw new AiUnavailableException("模型输出的 JSON 不合法", e);
        }
        boolean present = n.path("has_obstacle").asBoolean(true);
        double confidence = clamp(n.path("confidence").asDouble(0.5), 0, 1);
        String code = n.path("type_code").asText("E99").trim().toUpperCase(Locale.ROOT);
        if (!validCodes.contains(code)) {
            code = "E99";
        }
        int severity = (int) clamp(n.path("severity").asInt(2), 1, 5);
        String description = n.path("description").asText("");
        if (description.length() > 80) {
            description = description.substring(0, 80);
        }
        double obstacleProb = present ? confidence : 1 - confidence;
        return new RecognitionResult(present, obstacleProb, code, severity, description, null, null, null);
    }

    private static double clamp(double v, double lo, double hi) {
        return Double.isNaN(v) ? lo : Math.max(lo, Math.min(hi, v));
    }
}
