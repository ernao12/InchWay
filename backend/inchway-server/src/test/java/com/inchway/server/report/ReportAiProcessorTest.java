package com.inchway.server.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inchway.server.ai.AiCalibration;
import com.inchway.server.ai.AiProperties;
import com.inchway.server.ai.AiRecognitionPort;
import com.inchway.server.ai.PhotoArtifacts;
import com.inchway.server.ai.RecognitionResult;
import com.inchway.server.media.ObjectStorage;
import com.inchway.server.media.StorageProperties;
import com.inchway.server.system.ObstacleTypeRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ReportAiProcessorTest {

    private static final String RAW_KEY = "reports/2026/11/27/abc.png";
    private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");
    private static final OffsetDateTime NOW_UTC = OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC);

    private final ReportRepository reports = mock(ReportRepository.class);
    private final ObjectStorage storage = mock(ObjectStorage.class);
    private final ObstacleTypeRepository types = mock(ObstacleTypeRepository.class);
    private final StorageProperties props = new StorageProperties("http://localhost:19000", null, "us-east-1", "", "",
            "raw", "public", Duration.ofMinutes(15), false);

    private ReportAiProcessor processor(RecognitionResult result) {
        return processor(result, AiCalibration.identity());
    }

    private ReportAiProcessor processor(RecognitionResult result, AiCalibration calibration) {
        AiRecognitionPort ai = request -> result;
        when(types.findAll()).thenReturn(List.of());
        when(reports.findById(7L)).thenReturn(Optional.of(new ReportRepository.ReportRow(7L, 1L, "AI_PENDING",
                116.4, 39.9, 5.0, null, null, null, null, null, null, null, null, OffsetDateTime.now(), RAW_KEY,
                null, null, "GNSS", null, null)));
        when(storage.get("raw", RAW_KEY)).thenReturn(new byte[] {9});
        return new ReportAiProcessor(reports, storage, props, ai, types, new ObjectMapper(), Runnable::run,
                new AiProperties(AiProperties.Mode.PYTHON, false, null, null, null), calibration,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    @DisplayName("有这个模型的校准表：ai_prob 存校准后的概率，ai_result 里留模型的原始概率（FR-S01）")
    void storesCalibratedProbability() {
        AiCalibration calibration = AiCalibration.fromJson(new ObjectMapper(),
                "{\"clip\": [0.01, 0.99], \"models\": {\"qwen-vl\": {\"x\": [0.5, 1.0], \"y\": [0.4, 0.8]}}}");
        processor(new RecognitionResult(true, 0.9, "A01", 3, "盲道上停着车", "python", "qwen-vl", "v1"), calibration)
                .run(7L);
        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Double> prob = ArgumentCaptor.forClass(Double.class);
        verify(reports).markAiDone(eq(7L), json.capture(), eq("qwen-vl"), eq("v1"), prob.capture(), eq(NOW_UTC));
        assertEquals(0.72, prob.getValue(), 1e-9);
        assertTrue(json.getValue().contains("\"obstacleProb\":0.9"), "ai_result 留原始概率：" + json.getValue());
    }

    @Test
    @DisplayName("Python 服务给了打码图和 pHash：打码图存进公开桶（扩展名改 .jpg），pHash 记进 report_media，都不写进 ai_result")
    void storesPhotoArtifacts() {
        RecognitionResult result = new RecognitionResult(true, 0.9, "A01", 3, "盲道上停着车", "python", "qwen-vl",
                "v1", new PhotoArtifacts(new byte[] {1, 2, 3}, 0xF0F0L));
        processor(result).run(7L);

        verify(storage).put(eq("public"), eq("reports/2026/11/27/abc.jpg"), aryEq(new byte[] {1, 2, 3}),
                eq("image/jpeg"));
        verify(reports).updateMediaArtifacts(7L, "reports/2026/11/27/abc.jpg", 0xF0F0L);
        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(reports).markAiDone(eq(7L), json.capture(), eq("qwen-vl"), eq("v1"), eq(0.9), eq(NOW_UTC));
        assertFalse(json.getValue().contains("photo"), "照片处理结果不写进 ai_result：" + json.getValue());
    }

    @Test
    @DisplayName("mock 和 Java 直连没有打码图：只记识别结果和识别完成的时刻（取注入的 Clock）")
    void noArtifacts() {
        processor(new RecognitionResult(true, 0.8, "E99", 2, "模拟", "mock", "mock", "v1")).run(7L);
        verify(storage, never()).put(eq("public"), anyString(), any(), anyString());
        verify(reports, never()).updateMediaArtifacts(anyLong(), any(), any());
        verify(reports).markAiDone(eq(7L), anyString(), eq("mock"), eq("v1"), eq(0.8), eq(NOW_UTC));
    }
}
