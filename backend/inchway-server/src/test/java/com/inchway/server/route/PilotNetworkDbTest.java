package com.inchway.server.route;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inchway.common.geo.CoordTransformer;
import com.inchway.common.geo.Crs;
import com.inchway.common.geo.LngLat;
import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.RequiresDatabase;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 试点路网验收（规划 v1.28 §10.5 S2 的退出条件）。数据来自 network-import 生成的 R__pilot_network.sql，
 * Flyway 在测试库里同样加载；重新生成路网后这些断言应当仍然成立。
 */
@RequiresDatabase
class PilotNetworkDbTest extends AbstractDbTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private JdbcClient jdbc;

    @Test
    @DisplayName("两个片区都已加载，合计不少于 300 条边（S2），每个片区只有一个连通分量")
    void eachZoneConnected() {
        long edges = jdbc.sql("SELECT count(*) FROM ped_edge WHERE zone IS NOT NULL").query(Long.class).single();
        assertTrue(edges >= 300, "S2 要求两个片区合计不少于 300 条边，现在 " + edges + " 条");
        Map<String, Long> components = jdbc.sql("""
                        SELECT n.zone, count(DISTINCT c.component) AS k
                        FROM pgr_connectedComponents(
                            'SELECT id, source, target, length_m AS cost, length_m AS reverse_cost
                             FROM ped_edge WHERE zone IS NOT NULL') c
                        JOIN ped_node n ON n.id = c.node
                        GROUP BY n.zone
                        """)
                .query((rs, i) -> Map.entry(rs.getString("zone"), rs.getLong("k"))).list().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        assertEquals(Map.of("CAMPUS", 1L, "HUAZHUANG", 1L), components);
        assertEquals(List.of("A", "B", "C", "D"), jdbc.sql(
                "SELECT entrance_code FROM metro_entrance WHERE station_name = '花庄站' ORDER BY entrance_code")
                .query(String.class).list());
    }

    @Test
    @DisplayName("终点设为花庄站：从 A 口出发，轮椅画像推荐 C 口，并说明 A 口直梯暂停使用；拉杆箱画像 A 口的楼梯仍可走")
    void huazhuangExits() throws Exception {
        String token = token("public1");
        double[] a = entrance("A");
        JsonNode wc = plan(token, a, null, "WC_M", "花庄站");
        assertEquals("C", wc.at("/station/chosenCode").asText(), wc.toString());
        String reason = wc.at("/station/reason").asText();
        assertTrue(reason.startsWith("推荐 C 口：有直梯"), reason);
        assertTrue(reason.contains("A 口直梯暂停使用"), reason);
        List<String> notesA = notes(option(wc, "A"));
        assertTrue(notesA.stream().anyMatch(n -> n.startsWith("直梯暂停使用")), notesA.toString());
        assertFalse(notesA.contains("有直梯"), "停用的直梯不再说“有直梯”");
        assertFalse(notesA.stream().anyMatch(n -> n.contains("只有台阶")), "原因已经说清楚，不再加泛泛的说明");

        JsonNode lug = plan(token, a, null, "LUG", "花庄站");
        assertTrue(option(lug, "A").get("reachable").asBoolean(), "拉杆箱可以走 A 口的楼梯");
        assertEquals("A", lug.at("/station/chosenCode").asText());
        String lugReason = lug.at("/station/reason").asText();
        assertTrue(lugReason.startsWith("推荐 A 口：走楼梯进站，直梯暂停使用"), "按路线实际走的楼梯说明，不说“有直梯”：" + lugReason);
    }

    @Test
    @DisplayName("起点在校园片区、终点在花庄站片区（点或车站）时，直接提示不在同一个试点片区")
    void crossZone() throws Exception {
        String token = token("public1");
        double[] campus = anyJunction("CAMPUS");
        double[] station = anyJunction("HUAZHUANG");
        for (Map<String, Object> body : List.of(body(campus, station, "VI", null), body(campus, null, "VI", "花庄站"))) {
            JsonNode resp = mapper.readTree(call(token, body).andExpect(status().isBadRequest())
                    .andReturn().getResponse().getContentAsString());
            String message = resp.get("message").asText();
            assertTrue(message.contains("不在同一个试点片区") && message.contains("校园片区")
                    && message.contains("花庄站片区"), message);
        }
    }

    @Test
    @DisplayName("每个片区随机抽 10 对路口，按视障画像都能规划出路线（S2：片区内任意两点可规划）")
    void randomPairsRoutable() throws Exception {
        String token = token("public1");
        Random random = new Random(20261202);
        for (String zone : List.of("CAMPUS", "HUAZHUANG")) {
            List<double[]> junctions = jdbc.sql("""
                            SELECT ST_X(geom) AS lng, ST_Y(geom) AS lat FROM ped_node
                            WHERE zone = :zone AND node_type = 'JUNCTION' ORDER BY id
                            """)
                    .param("zone", zone)
                    .query((rs, i) -> new double[] {rs.getDouble("lng"), rs.getDouble("lat")}).list();
            for (int k = 0; k < 10; k++) {
                double[] p = junctions.get(random.nextInt(junctions.size()));
                double[] q = junctions.get(random.nextInt(junctions.size()));
                if (p == q) {
                    continue;
                }
                JsonNode plan = plan(token, p, q, "VI", null);
                assertFalse(plan.get("route").isNull(), zone + " 第 " + k + " 对：" + plan.get("unreachableReason"));
            }
        }
    }

    @Test
    @DisplayName("管理端路网图层：返回片区、带来源和封闭原因的边、A–D 出入口和站厅；按 crs 换坐标；公众账号被拒；不存在的片区 404")
    void networkLayer() throws Exception {
        String operator = token("operator");
        JsonNode wgs = data(mvc.perform(get("/api/v1/admin/network").param("zone", "HUAZHUANG").param("crs", "WGS84")
                .header("Authorization", operator)).andExpect(status().isOk()));
        assertEquals("HUAZHUANG", wgs.at("/zones/0/code").asText());
        assertEquals(1, wgs.get("zones").size());
        long dbEdges = jdbc.sql("SELECT count(*) FROM ped_edge WHERE zone = 'HUAZHUANG'").query(Long.class).single();
        assertEquals(dbEdges, wgs.get("edges").size());
        Set<String> origins = new java.util.HashSet<>();
        wgs.get("edges").forEach(e -> origins.add(e.get("origin").asText()));
        assertTrue(origins.containsAll(Set.of("OSM", "GAP", "STATION")), origins.toString());
        boolean closedElevator = false;
        for (JsonNode e : wgs.get("edges")) {
            if ("ELEVATOR".equals(e.get("type").asText()) && e.get("closureNote").asText("").startsWith("直梯暂停使用")) {
                closedElevator = true;
            }
        }
        assertTrue(closedElevator, "A 口停用的直梯带封闭原因");
        List<String> codes = new ArrayList<>();
        long halls = 0;
        for (JsonNode n : wgs.get("nodes")) {
            if ("METRO_ENTRANCE".equals(n.get("type").asText())) {
                codes.add(n.get("entranceCode").asText());
            } else if ("STATION_HALL".equals(n.get("type").asText())) {
                halls++;
            }
        }
        codes.sort(null);
        assertEquals(List.of("A", "B", "C", "D"), codes);
        assertEquals(1, halls);

        JsonNode gcj = data(mvc.perform(get("/api/v1/admin/network").param("zone", "HUAZHUANG").param("crs", "GCJ02")
                .header("Authorization", operator)).andExpect(status().isOk()));
        JsonNode n0 = wgs.at("/nodes/0");
        LngLat expected = CoordTransformer.fromWgs84(new LngLat(n0.get("lng").asDouble(), n0.get("lat").asDouble()), Crs.GCJ02);
        assertEquals(expected.lng(), gcj.at("/nodes/0/lng").asDouble(), 1e-9);
        assertEquals(expected.lat(), gcj.at("/nodes/0/lat").asDouble(), 1e-9);

        mvc.perform(get("/api/v1/admin/network").header("Authorization", token("public1"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/admin/network").param("zone", "NOPE").header("Authorization", operator))
                .andExpect(status().isNotFound());
        JsonNode all = data(mvc.perform(get("/api/v1/admin/network").header("Authorization", operator)));
        assertEquals(2, all.get("zones").size(), "不传片区时返回全部");
    }

    @Test
    @DisplayName("试点片区接口：返回两个片区，中心在外包框内；按 crs 换坐标")
    void zonesEndpoint() throws Exception {
        String token = token("public1");
        JsonNode wgs = data(mvc.perform(get("/api/v1/routes/zones").param("crs", "WGS84").header("Authorization", token))
                .andExpect(status().isOk()));
        assertEquals(List.of("CAMPUS", "HUAZHUANG"), List.of(wgs.get(0).get("code").asText(), wgs.get(1).get("code").asText()));
        for (JsonNode z : wgs) {
            assertTrue(z.get("west").asDouble() < z.get("lng").asDouble() && z.get("lng").asDouble() < z.get("east").asDouble());
            assertTrue(z.get("south").asDouble() < z.get("lat").asDouble() && z.get("lat").asDouble() < z.get("north").asDouble());
        }
        JsonNode gcj = data(mvc.perform(get("/api/v1/routes/zones").header("Authorization", token)).andExpect(status().isOk()));
        assertTrue(Math.abs(gcj.at("/1/lng").asDouble() - wgs.at("/1/lng").asDouble()) > 0.001, "默认 GCJ-02，和 WGS-84 差几百米");
    }

    private JsonNode data(ResultActions result) throws Exception {
        return mapper.readTree(result.andReturn().getResponse().getContentAsString()).get("data");
    }

    // ---- 辅助 ----

    private double[] entrance(String code) {
        return jdbc.sql("""
                        SELECT ST_X(n.geom) AS lng, ST_Y(n.geom) AS lat
                        FROM metro_entrance me JOIN ped_node n ON n.id = me.node_id
                        WHERE me.station_name = '花庄站' AND me.entrance_code = :c
                        """)
                .param("c", code).query((rs, i) -> new double[] {rs.getDouble("lng"), rs.getDouble("lat")}).single();
    }

    private double[] anyJunction(String zone) {
        return jdbc.sql("""
                        SELECT ST_X(geom) AS lng, ST_Y(geom) AS lat FROM ped_node
                        WHERE zone = :zone AND node_type = 'JUNCTION' ORDER BY id LIMIT 1
                        """)
                .param("zone", zone).query((rs, i) -> new double[] {rs.getDouble("lng"), rs.getDouble("lat")}).single();
    }

    private Map<String, Object> body(double[] from, double[] to, String profile, String station) {
        Map<String, Object> b = new HashMap<>();
        b.put("from", Map.of("lng", from[0], "lat", from[1]));
        if (to != null) {
            b.put("to", Map.of("lng", to[0], "lat", to[1]));
        }
        if (station != null) {
            b.put("stationName", station);
        }
        b.put("profile", profile);
        b.put("crs", "WGS84");
        return b;
    }

    private JsonNode plan(String token, double[] from, double[] to, String profile, String station) throws Exception {
        String body = call(token, body(from, to, profile, station)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(body).get("data");
    }

    private ResultActions call(String token, Map<String, Object> body) throws Exception {
        return mvc.perform(post("/api/v1/routes/plan").header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)));
    }

    private static JsonNode option(JsonNode plan, String code) {
        for (JsonNode o : plan.at("/station/entrances")) {
            if (code.equals(o.get("code").asText())) {
                return o;
            }
        }
        throw new AssertionError("没有出入口 " + code);
    }

    private static List<String> notes(JsonNode option) {
        List<String> out = new ArrayList<>();
        option.get("notes").forEach(n -> out.add(n.asText()));
        return out;
    }

    private String token(String username) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("username", username, "password", DEMO_PASSWORD))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String token = "Bearer " + mapper.readTree(body).at("/data/token").asText();
        mvc.perform(put("/api/v1/me/consents/PROFILE").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"policyVersion\":\"v1\"}"))
                .andExpect(status().isOk());
        return token;
    }
}
