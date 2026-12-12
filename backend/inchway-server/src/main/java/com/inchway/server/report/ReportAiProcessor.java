package com.inchway.server.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inchway.server.ai.AiCalibration;
import com.inchway.server.ai.AiProperties;
import com.inchway.server.ai.AiRecognitionPort;
import com.inchway.server.ai.PhotoArtifacts;
import com.inchway.server.ai.RecognitionRequest;
import com.inchway.server.ai.RecognitionResult;
import com.inchway.server.media.ObjectStorage;
import com.inchway.server.media.StorageProperties;
import com.inchway.server.system.ObstacleTypeRepository;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;

/**
 * 草稿的 AI 识别：默认在后台线程里做，客户端轮询 GET /reports/{id} 拿结果。
 * 识别失败只把草稿标为 AI_FAILED，用户仍可自己选类型提交——上报本身永远不失败（规划 §4.9）。
 */
@Component
public class ReportAiProcessor {

    private static final Logger log = LoggerFactory.getLogger(ReportAiProcessor.class);

    private final ReportRepository reports;
    private final ObjectStorage storage;
    private final StorageProperties storageProperties;
    private final AiRecognitionPort ai;
    private final ObstacleTypeRepository types;
    private final ObjectMapper mapper;
    private final TaskExecutor executor;
    private final boolean async;
    private final AiCalibration calibration;
    private final Clock clock;

    /**
     * 执行器指定用 Spring Boot 的 applicationTaskExecutor：开了定时任务以后，taskScheduler 也是 TaskExecutor，
     * 不指定会因为有两个候选而启动失败（ApplicationStartupDbTest 覆盖这种情况）。
     */
    public ReportAiProcessor(ReportRepository reports, ObjectStorage storage, StorageProperties storageProperties,
                             AiRecognitionPort ai, ObstacleTypeRepository types, ObjectMapper mapper,
                             @Qualifier(TaskExecutionAutoConfiguration.APPLICATION_TASK_EXECUTOR_BEAN_NAME)
                             TaskExecutor executor, AiProperties aiProperties, AiCalibration calibration,
                             Clock clock) {
        this.reports = reports;
        this.storage = storage;
        this.storageProperties = storageProperties;
        this.ai = ai;
        this.types = types;
        this.mapper = mapper;
        this.executor = executor;
        this.async = aiProperties.async();
        this.calibration = calibration;
        this.clock = clock;
    }

    public void process(long reportId) {
        if (async) {
            executor.execute(() -> run(reportId));
        } else {
            run(reportId);
        }
    }

    /**
     * 后端启动时接着识别停在 AI_PENDING 的草稿：上次停机时正在识别的草稿没人接着做，会一直停在“识别中”，
     * 客户端一直轮询，草稿也不能提交（概要设计 OI-D2）。原图在对象存储里，有草稿 ID 就能重新识别。
     * 查不了库时只记日志，不影响启动。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        try {
            resumePending();
        } catch (RuntimeException e) {
            log.warn("没能接着识别停在“识别中”的草稿：{}", e.getMessage());
        }
    }

    /** 把停在 AI_PENDING 的草稿重新交给识别，返回条数。 */
    int resumePending() {
        List<Long> ids = reports.findAiPendingIds();
        if (!ids.isEmpty()) {
            log.info("接着识别停在“识别中”的草稿：{} 条", ids.size());
        }
        ids.forEach(this::process);
        return ids.size();
    }

    void run(long reportId) {
        try {
            ReportRepository.ReportRow r = reports.findById(reportId).orElseThrow();
            byte[] image = storage.get(storageProperties.rawBucket(), r.mediaKey());
            String contentType = r.mediaKey().endsWith(".png") ? "image/png" : "image/jpeg";
            List<RecognitionRequest.TypeOption> taxonomy = types.findAll().stream()
                    .map(t -> new RecognitionRequest.TypeOption(t.code(), t.name(), t.example()))
                    .toList();
            RecognitionResult result = ai.recognize(new RecognitionRequest(image, contentType, taxonomy));
            storePhotoArtifacts(reportId, r.mediaKey(), result.photo());
            // ai_result 里留模型的原始概率，ai_prob 存校准后的 a（融合用它，FR-S01）
            double aiProb = calibration.apply(result.model(), result.obstacleProb());
            reports.markAiDone(reportId, mapper.writeValueAsString(result), result.model(), result.promptVersion(),
                    aiProb, now());
        } catch (Exception e) {
            log.warn("上报 {} 的 AI 识别失败：{}", reportId, e.getMessage());
            Map<String, Object> failure = new LinkedHashMap<>();
            failure.put("failed", true);
            failure.put("error", e.getClass().getSimpleName());
            try {
                reports.markAiFailed(reportId, mapper.writeValueAsString(failure), now());
            } catch (Exception inner) {
                log.error("上报 {} 无法标记为 AI_FAILED", reportId, inner);
            }
        }
    }

    /** AI 初筛结束的时刻（上报时间线用，FR-U04）：取注入的时钟。 */
    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    /**
     * 打码图存进公开桶（键与原图相同、扩展名改成 .jpg），pHash 记进 report_media。
     * 这两项只是附带产出，保存失败只记日志，不影响识别结果。
     */
    private void storePhotoArtifacts(long reportId, String rawKey, PhotoArtifacts photo) {
        if (photo == null) {
            return;
        }
        try {
            String publicKey = null;
            if (photo.redactedJpeg() != null) {
                publicKey = rawKey.replaceFirst("\\.[A-Za-z]+$", "") + ".jpg";
                storage.put(storageProperties.publicBucket(), publicKey, photo.redactedJpeg(), "image/jpeg");
            }
            reports.updateMediaArtifacts(reportId, publicKey, photo.phash());
        } catch (Exception e) {
            log.warn("上报 {} 的打码图或 pHash 保存失败：{}", reportId, e.getMessage());
        }
    }
}
