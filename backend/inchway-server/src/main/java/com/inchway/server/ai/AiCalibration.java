package com.inchway.server.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 置信度校准（规划 §6.1.1 第 4 步，FR-S01）：模型自报的“有障碍”概率普遍偏高，按实验一在校准集上拟合的
 * 保序回归表换成校准概率 a，再写进 obstacle_report.ai_prob、交给融合引擎；ai_result 里仍保留模型的原始值。
 * 表里的 y 已去掉校准集里有障碍的比例（base_rate）：融合引擎把 logit a 当似然比用，类型先验另算，
 * 校准集的比例由候选图怎么抽决定，不能带进线上。
 *
 * <p>表在 classpath 的 {@code ai/calibration.json}，格式同 {@code ml/eval/exp1_report.py} 输出的
 * {@code ml/reports/exp1/calibration.json}：每个模型一张表（x 升序、y 单调不减），表内线性插值，表外取两端的值，
 * 结果截到 clip 范围（对数几率不能取 0 和 1）。表里没有的模型（模拟 AI、没评测过的模型）原样返回。
 */
@Component
public class AiCalibration {

    static final String RESOURCE = "ai/calibration.json";
    private static final Logger log = LoggerFactory.getLogger(AiCalibration.class);

    private final Map<String, Table> tables;

    @Autowired
    public AiCalibration(ObjectMapper mapper) {
        this(read(mapper, RESOURCE));
    }

    AiCalibration(Map<String, Table> tables) {
        this.tables = Map.copyOf(tables);
        if (!this.tables.isEmpty()) {
            log.info("置信度校准表：{}", this.tables.keySet());
        }
    }

    /** 不做校准（测试和没有评测结果时用）。 */
    public static AiCalibration identity() {
        return new AiCalibration(Map.of());
    }

    /** 从 JSON 文本建（测试用）。 */
    public static AiCalibration fromJson(ObjectMapper mapper, String json) {
        try {
            return new AiCalibration(parse(mapper.readTree(json)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 校准后的概率；model 为 null 或没有这个模型的表时原样返回。 */
    public double apply(String model, double p) {
        Table t = model == null ? null : tables.get(model);
        return t == null ? p : t.apply(p);
    }

    public boolean covers(String model) {
        return model != null && tables.containsKey(model);
    }

    static Map<String, Table> read(ObjectMapper mapper, String resource) {
        try (InputStream in = AiCalibration.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                log.info("没有置信度校准表 {}，AI 概率不校准", resource);
                return Map.of();
            }
            return parse(mapper.readTree(in));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Map<String, Table> parse(JsonNode root) {
        double lo = root.path("clip").path(0).asDouble(0.01);
        double hi = root.path("clip").path(1).asDouble(0.99);
        if (!(0 < lo && lo < hi && hi < 1)) {
            throw new IllegalArgumentException("clip 必须满足 0 < 下限 < 上限 < 1");
        }
        Map<String, Table> out = new HashMap<>();
        root.path("models").fields().forEachRemaining(e -> out.put(e.getKey(), Table.of(e.getValue(), lo, hi)));
        return out;
    }

    record Table(double[] x, double[] y, double lo, double hi) {

        static Table of(JsonNode n, double lo, double hi) {
            double[] x = numbers(n.path("x"));
            double[] y = numbers(n.path("y"));
            if (x.length == 0 || x.length != y.length) {
                throw new IllegalArgumentException("校准表的 x、y 要一样长且不为空");
            }
            for (int i = 1; i < x.length; i++) {
                if (x[i] < x[i - 1] || y[i] < y[i - 1]) {
                    throw new IllegalArgumentException("校准表的 x、y 都必须单调不减");
                }
            }
            return new Table(x, y, lo, hi);
        }

        private static double[] numbers(JsonNode array) {
            double[] out = new double[array.size()];
            for (int i = 0; i < out.length; i++) {
                out[i] = array.get(i).asDouble();
            }
            return out;
        }

        /** 和 numpy.interp 相同：表外取两端的值，表内线性插值。 */
        double apply(double p) {
            double v;
            if (p <= x[0]) {
                v = y[0];
            } else if (p >= x[x.length - 1]) {
                v = y[y.length - 1];
            } else {
                int i = 1;
                while (x[i] < p) {
                    i++;
                }
                double span = x[i] - x[i - 1];
                v = span == 0 ? y[i] : y[i - 1] + (y[i] - y[i - 1]) * (p - x[i - 1]) / span;
            }
            return Math.max(lo, Math.min(hi, v));
        }
    }
}
