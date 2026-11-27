package com.inchway.server.system;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 读取分类表 obstacle_type（种子数据见迁移脚本 V3）。 */
@Repository
public class ObstacleTypeRepository {

    /** 出行画像的固定顺序（规划 §3.3）；JSONB 不保留键的顺序，返回前按它重排。 */
    static final List<String> PROFILE_ORDER = List.of("WC_M", "WC_E", "STR", "LUG", "VI", "ELD");

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    public ObstacleTypeRepository(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public List<ObstacleTypeView> findAll() {
        return jdbc.sql("""
                        SELECT code, category, name, example, default_severity, half_life_hours, prior,
                               affects_routing, profile_effect::text AS profile_effect
                        FROM obstacle_type
                        ORDER BY code
                        """)
                .query((rs, rowNum) -> new ObstacleTypeView(
                        rs.getString("code"),
                        rs.getString("category"),
                        rs.getString("name"),
                        rs.getString("example"),
                        rs.getInt("default_severity"),
                        rs.getObject("half_life_hours", Double.class),
                        rs.getDouble("prior"),
                        rs.getBoolean("affects_routing"),
                        orderedEffects(rs.getString("profile_effect"))))
                .list();
    }

    private Map<String, Object> orderedEffects(String json) {
        Map<String, Object> raw;
        try {
            raw = mapper.readValue(json, MAP_TYPE);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("obstacle_type.profile_effect 不是合法 JSON", e);
        }
        Map<String, Object> ordered = new LinkedHashMap<>();
        for (String profile : PROFILE_ORDER) {
            if (raw.containsKey(profile)) {
                ordered.put(profile, raw.get(profile));
            }
        }
        raw.forEach(ordered::putIfAbsent);
        return ordered;
    }
}
