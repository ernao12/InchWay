package com.inchway.server.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import org.springframework.stereotype.Component;

/** 把 obstacle_report.ai_result（JSON）转成接口视图；上报、复核共用。 */
@Component
public class AiViewMapper {

    private static final ReportView.AiView FAILED = new ReportView.AiView(true, null, null, null, null, null, null, null);

    private final ObjectMapper mapper;

    public AiViewMapper(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /** 识别中（ai_result 为空）返回 null；识别失败或 JSON 读不出来时返回 failed = true。 */
    public ReportView.AiView toView(String aiResultJson) {
        if (aiResultJson == null) {
            return null;
        }
        try {
            JsonNode n = mapper.readTree(aiResultJson);
            if (n.path("failed").asBoolean(false)) {
                return FAILED;
            }
            return new ReportView.AiView(false, n.path("obstaclePresent").asBoolean(),
                    n.path("obstacleProb").asDouble(), n.path("typeCode").asText(null), n.path("severity").asInt(),
                    n.path("description").asText(null), n.path("provider").asText(null), n.path("model").asText(null));
        } catch (IOException e) {
            return FAILED;
        }
    }

    /** AI 建议的类型；识别中或失败时为 null。 */
    public String suggestedTypeCode(String aiResultJson) {
        ReportView.AiView v = toView(aiResultJson);
        return v == null || v.failed() ? null : v.typeCode();
    }
}
