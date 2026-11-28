package com.inchway.server.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ReviewPolicyTest {

    @Test
    @DisplayName("AI 识别失败一律进队列，并记下其他命中的条件")
    void aiFailed() {
        assertEquals(List.of(ReviewReason.AI_FAILED), ReviewPolicy.forAiFailed(3, 0.6));
        assertEquals(List.of(ReviewReason.AI_FAILED, ReviewReason.HIGH_SEVERITY, ReviewReason.LOW_REPUTATION),
                ReviewPolicy.forAiFailed(4, 0.39));
    }

    @Test
    @DisplayName("融合后按 §4.8(a) 的条件判断，边界值算命中")
    void afterFusion() {
        assertTrue(ReviewPolicy.afterFusion(3, 0.80, 0.6, "A01", "A01").isEmpty(), "都不命中时不复核");
        assertEquals(List.of(ReviewReason.HIGH_SEVERITY), ReviewPolicy.afterFusion(4, 0.80, 0.6, "A01", "A01"));
        assertEquals(List.of(ReviewReason.UNCERTAIN), ReviewPolicy.afterFusion(3, 0.50, 0.6, "A01", "A01"));
        assertEquals(List.of(ReviewReason.UNCERTAIN), ReviewPolicy.afterFusion(3, 0.75, 0.6, "A01", "A01"));
        assertTrue(ReviewPolicy.afterFusion(3, 0.49, 0.6, "A01", "A01").isEmpty());
        assertEquals(List.of(ReviewReason.LOW_REPUTATION), ReviewPolicy.afterFusion(3, 0.80, 0.39, "A01", "A01"));
        assertEquals(List.of(ReviewReason.TYPE_CHANGED), ReviewPolicy.afterFusion(3, 0.80, 0.6, "E99", "A01"));
        assertTrue(ReviewPolicy.afterFusion(3, 0.80, 0.6, null, "A01").isEmpty(), "没有 AI 建议时不算改类");
    }

    @Test
    @DisplayName("优先级 = 严重度 × 不确定性 × (1 + 等待小时数)")
    void priority() {
        assertEquals(5.0, ReviewPolicy.priority(5, null, Duration.ZERO), 1e-9, "没融合的上报不确定性按 1");
        assertEquals(3.0, ReviewPolicy.priority(3, 0.5, Duration.ZERO), 1e-9);
        assertEquals(0.0, ReviewPolicy.priority(3, 1.0, Duration.ZERO), 1e-9);
        assertEquals(2 * 0.8 * 3, ReviewPolicy.priority(2, 0.6, Duration.ofHours(2)), 1e-9);
        assertTrue(ReviewPolicy.priority(2, 0.6, Duration.ofHours(10)) > ReviewPolicy.priority(5, null, Duration.ZERO),
                "等得够久的低严重度任务会排到前面");
    }
}
