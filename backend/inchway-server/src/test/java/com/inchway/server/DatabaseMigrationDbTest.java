package com.inchway.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.RequiresDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Flyway 迁移：建表、函数、种子数据。 */
@RequiresDatabase
class DatabaseMigrationDbTest extends AbstractDbTest {

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private ObjectMapper mapper;

    @Test
    @DisplayName("全部迁移按顺序执行成功")
    void migrationsApplied() {
        List<Map<String, Object>> rows = jdbc.sql("""
                SELECT version, success FROM flyway_schema_history
                WHERE version IS NOT NULL ORDER BY installed_rank
                """).query().listOfRows();
        assertEquals(List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14"), rows.stream().map(r -> r.get("version")).toList());
        assertTrue(rows.stream().allMatch(r -> Boolean.TRUE.equals(r.get("success"))));
    }

    @Test
    @DisplayName("PostGIS 和 pgRouting 可用")
    void spatialExtensionsAvailable() {
        assertNotNull(jdbc.sql("SELECT postgis_version()").query(String.class).single());
        assertNotNull(jdbc.sql("SELECT pgr_version()").query(String.class).single());
    }

    @Test
    @DisplayName("核心表都已建好")
    void coreTablesExist() {
        List<String> tables = jdbc.sql("""
                SELECT table_name FROM information_schema.tables
                WHERE table_schema = 'public' AND table_type = 'BASE TABLE'
                """).query(String.class).list();
        for (String t : List.of("obstacle_type", "ped_node", "ped_edge", "metro_entrance", "edge_penalty", "pilot_zone",
                "obstacle_event", "obstacle_evidence", "obstacle_report", "report_media", "user_reputation",
                "sys_org", "sys_user")) {
            assertTrue(tables.contains(t), "缺少表 " + t);
        }
    }

    @Test
    @DisplayName("分类表种子数据与 data/taxonomy/obstacle-types.json 逐项一致")
    void seedMatchesTaxonomyJson() throws IOException {
        JsonNode types = mapper.readTree(Files.readString(taxonomyJson())).get("types");
        assertEquals(types.size(), jdbc.sql("SELECT count(*) FROM obstacle_type").query(Long.class).single());

        for (JsonNode t : types) {
            String code = t.get("code").asText();
            Map<String, Object> row = jdbc.sql("""
                    SELECT category, name, example, default_severity, half_life_hours, prior, affects_routing,
                           profile_effect::text AS profile_effect
                    FROM obstacle_type WHERE code = ?
                    """).param(code).query().singleRow();
            assertEquals(t.get("category").asText(), row.get("category"), code);
            assertEquals(t.get("name").asText(), row.get("name"), code);
            assertEquals(t.get("example").asText(), row.get("example"), code);
            assertEquals(t.get("defaultSeverity").asInt(), ((Number) row.get("default_severity")).intValue(), code);
            JsonNode halfLife = t.get("halfLifeHours");
            if (halfLife.isNull()) {
                assertEquals(null, row.get("half_life_hours"), code + " 应为永久");
            } else {
                assertEquals(halfLife.asDouble(), ((Number) row.get("half_life_hours")).doubleValue(), 1e-12, code);
            }
            assertEquals(0.3, ((Number) row.get("prior")).doubleValue(), 1e-12, code);
            assertEquals(t.get("affectsRouting").asBoolean(), row.get("affects_routing"), code);
            assertEquals(t.get("effects"), mapper.readTree((String) row.get("profile_effect")), code);
        }
    }

    /** 从当前目录往上找仓库里的分类 JSON。 */
    private static Path taxonomyJson() {
        for (Path dir = Paths.get("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path p = dir.resolve("data").resolve("taxonomy").resolve("obstacle-types.json");
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        throw new IllegalStateException("找不到 data/taxonomy/obstacle-types.json");
    }
}
