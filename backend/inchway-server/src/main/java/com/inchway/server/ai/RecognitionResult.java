package com.inchway.server.ai;

import com.fasterxml.jackson.annotation.JsonIgnore;

/**
 * 统一的识别结果（三种实现输出同一个结构）。整条记录会序列化进 obstacle_report.ai_result，
 * 照片处理结果 {@link #photo()} 例外：它单独存进对象存储和 report_media，不写进 JSON。
 *
 * @param obstaclePresent 模型判断照片里是否有无障碍障碍
 * @param obstacleProb    “照片里有障碍”的概率，作为融合引擎的 AI 证据 a（§6.2.2）
 * @param typeCode        建议的类型编码，不在字典里时为 E99
 * @param severity        建议的严重等级 1–5
 * @param description     一句话描述（不描述人脸、车牌）
 * @param provider        mock | python | qwen | glm | doubao
 * @param model           实际使用的模型
 * @param promptVersion   提示词版本
 * @param photo           打码图与 pHash，只有 Python 服务给，其他实现为 null
 */
public record RecognitionResult(
        boolean obstaclePresent,
        double obstacleProb,
        String typeCode,
        int severity,
        String description,
        String provider,
        String model,
        String promptVersion,
        @JsonIgnore PhotoArtifacts photo) {

    /** 没有照片处理结果（mock、Java 直连）。 */
    public RecognitionResult(boolean obstaclePresent, double obstacleProb, String typeCode, int severity,
                             String description, String provider, String model, String promptVersion) {
        this(obstaclePresent, obstacleProb, typeCode, severity, description, provider, model, promptVersion, null);
    }

    public RecognitionResult withSource(String provider, String model, String promptVersion) {
        return new RecognitionResult(obstaclePresent, obstacleProb, typeCode, severity, description,
                provider, model, promptVersion, photo);
    }

    public RecognitionResult withPhoto(PhotoArtifacts photo) {
        return new RecognitionResult(obstaclePresent, obstacleProb, typeCode, severity, description,
                provider, model, promptVersion, photo);
    }
}
