package com.inchway.server.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AiCalibrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TABLE = """
            {"clip": [0.01, 0.99], "models": {
              "qwen3.5-flash": {"x": [0.05, 0.6, 0.9, 0.95], "y": [0.0, 0.5, 0.8, 1.0], "n_calib": 95}}}
            """;

    @Test
    @DisplayName("表内线性插值（和 numpy.interp 一致），表外取两端的值，结果截到 [0.01, 0.99]")
    void interpolatesAndClips() {
        AiCalibration c = AiCalibration.fromJson(MAPPER, TABLE);
        assertEquals(0.65, c.apply("qwen3.5-flash", 0.75), 1e-9);
        assertEquals(0.8, c.apply("qwen3.5-flash", 0.9), 1e-9);
        assertEquals(0.9, c.apply("qwen3.5-flash", 0.925), 1e-9);
        assertEquals(0.01, c.apply("qwen3.5-flash", 0.0), 1e-9, "表外取 y[0] = 0，再截到下限");
        assertEquals(0.99, c.apply("qwen3.5-flash", 1.0), 1e-9, "表外取 y[末] = 1，再截到上限");
    }

    @Test
    @DisplayName("表里没有的模型、模型名为空：原样返回")
    void unknownModelUnchanged() {
        AiCalibration c = AiCalibration.fromJson(MAPPER, TABLE);
        assertEquals(0.93, c.apply("mock", 0.93), 1e-12);
        assertEquals(0.93, c.apply(null, 0.93), 1e-12);
        assertTrue(c.covers("qwen3.5-flash"));
        assertFalse(c.covers("glm-4.6v"));
    }

    @Test
    @DisplayName("仓库里的校准表能读，模型表为空时不校准")
    void bundledTableLoads() {
        AiCalibration c = new AiCalibration(MAPPER);
        assertEquals(0.42, c.apply("qwen3.5-flash", 0.42), 1e-12);
    }

    @Test
    @DisplayName("表不单调、长度不一致、clip 不合法时拒绝启动")
    void rejectsBadTables() {
        assertThrows(IllegalArgumentException.class, () -> AiCalibration.fromJson(MAPPER,
                "{\"models\": {\"m\": {\"x\": [0.2, 0.1], \"y\": [0.1, 0.2]}}}"));
        assertThrows(IllegalArgumentException.class, () -> AiCalibration.fromJson(MAPPER,
                "{\"models\": {\"m\": {\"x\": [0.1, 0.2], \"y\": [0.3, 0.2]}}}"));
        assertThrows(IllegalArgumentException.class, () -> AiCalibration.fromJson(MAPPER,
                "{\"models\": {\"m\": {\"x\": [0.1, 0.2], \"y\": [0.3]}}}"));
        assertThrows(IllegalArgumentException.class, () -> AiCalibration.fromJson(MAPPER,
                "{\"clip\": [0, 1], \"models\": {}}"));
    }
}
