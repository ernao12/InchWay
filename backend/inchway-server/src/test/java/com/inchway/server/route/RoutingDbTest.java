package com.inchway.server.route;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inchway.common.geo.CoordTransformer;
import com.inchway.common.geo.Crs;
import com.inchway.common.geo.LngLat;
import com.inchway.fusion.EventStatus;
import com.inchway.server.obstacle.EventUpdated;
import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.RequiresDatabase;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 画像路由（FR-S06、规划 §5.6、§6.3、附录 A）。试点路网还没导入，这里在测试库里搭几张小路网，
 * 放在远离其他测试的地方（四川境内的公开坐标，与试点无关），每个测试用自己的一块。
 */
@RequiresDatabase
class RoutingDbTest extends AbstractDbTest {

    private static final double LAT = 30.0;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private Clock clock;

    @Autowired
    private EdgeSnapper snapper;

    @Autowired
    private ApplicationEventPublisher publisher;

    @Autowired
    private TransactionTemplate tx;

    @Test
    @DisplayName("属性倍率按附录 A：坡度分上下坡、台阶、扶梯单向、过街信号灯与提示音、净宽、路缘高差、路面、盲道")
    void edgeFactorRules() {
        assertEquals(1.5, f("SIDEWALK", 6, null, null, false, null, null, null, "WC_M", 1));
        assertEquals(1.2, f("SIDEWALK", 6, null, null, false, null, null, null, "WC_M", -1), "反向走就是下坡");
        assertEquals(3, f("SIDEWALK", 10, null, null, false, null, null, null, "WC_M", 1));
        assertEquals(-1, f("SIDEWALK", 13, null, null, false, null, null, null, "WC_M", 1));
        assertEquals(3, f("SIDEWALK", 13, null, null, false, null, null, null, "WC_E", 1));
        assertEquals(-1, f("SIDEWALK", 17, null, null, false, null, null, null, "WC_E", 1), "陡于 1:6 电动轮椅也不行");
        assertEquals(1.6, f("RAMP", 13, null, null, false, null, null, null, "STR", 1));
        assertEquals(-1, f("STAIRS", 0, null, null, false, null, null, null, "WC_E", 1));
        assertEquals(4, f("STAIRS", 0, null, null, false, null, null, null, "STR", 1));
        assertEquals(1.5, f("ESCALATOR", 0, null, null, false, null, null, null, "LUG", 1));
        assertEquals(-1, f("ESCALATOR", 0, null, null, false, null, null, null, "LUG", -1), "扶梯不能逆行");
        assertEquals(-1, f("ESCALATOR", 0, null, null, false, null, null, null, "STR", 1), "婴儿车不上扶梯");
        assertEquals(3, f("CROSSING", 0, null, null, false, null, false, null, "VI", 1));
        assertEquals(2, f("CROSSING", 0, null, null, false, null, true, false, "VI", 1), "有灯没有提示音");
        assertEquals(1, f("CROSSING", 0, null, null, false, null, true, true, "VI", 1));
        assertEquals(2, f("CROSSING", 0, null, null, false, null, null, null, "ELD", 1), "没标注信号灯按无灯算");
        assertEquals(-1, f("SIDEWALK", 0, 0.8, null, false, null, null, null, "WC_M", 1));
        assertEquals(2, f("SIDEWALK", 0, 0.8, null, false, null, null, null, "STR", 1));
        assertEquals(2, f("CURB_RAMP", 0, null, null, false, 2.0, null, null, "WC_M", 1));
        assertEquals(-1, f("CURB_RAMP", 0, null, null, false, 5.0, null, null, "WC_E", 1));
        assertEquals(1.5, f("CURB_RAMP", 0, null, null, false, 5.0, null, null, "STR", 1));
        assertEquals(3, f("FOOTWAY", 0, null, "GRAVEL", false, null, null, null, "WC_M", 1));
        assertEquals(0.8, f("SIDEWALK", 0, null, null, true, null, null, null, "VI", 1), 1e-12);
        assertEquals(40, jdbc.sql("SELECT fn_edge_extra_m('ELEVATOR', NULL)").query(Double.class).single());
        assertEquals(30, jdbc.sql("SELECT fn_edge_extra_m('CROSSING', TRUE)").query(Double.class).single());
        assertEquals(0, jdbc.sql("SELECT fn_edge_extra_m('CROSSING', FALSE)").query(Double.class).single());
    }

    @Test
    @DisplayName("轮椅绕开台阶走坡道，视障平时走台阶、台阶上有盲道占压时改走坡道；最短路走台阶；沿途事件提示，最短路上的障碍算“避开”")
    void stairsVersusRamp() throws Exception {
        String token = token("public1");
        double x = 100.000;
        long a = node(x, LAT, "JUNCTION");
        long b = node(x + 0.001, LAT, "JUNCTION");
        long c = node(x + 0.0005, LAT + 0.0006, "JUNCTION");
        long stairs = edge(a, b, "STAIRS", 100, 0);
        long up = edge(a, c, "RAMP", 90, 6);
        edge(c, b, "RAMP", 90, -6);
        JsonNode viBefore = plan(token, from(x, LAT), to(x + 0.001, LAT), "VI", false);
        assertEquals(List.of("STAIRS"), types(viBefore.get("route")), "台阶对视障只 ×1.2");
        assertTrue(viBefore.get("shortest").isNull(), "compare = false 时不给最短路");

        long onStairs = event("A01", "ACTIVE", 3.0, x + 0.0005, LAT);
        attach(onStairs, stairs);
        long puddle = event("C04", "PENDING", 0.0, x + 0.0002, LAT + 0.0003);
        attach(puddle, up);

        JsonNode wc = plan(token, from(x, LAT), to(x + 0.001, LAT), "WC_M", null);
        JsonNode route = wc.get("route");
        assertEquals(List.of("RAMP", "RAMP"), types(route));
        assertEquals(180, route.get("lengthM").asDouble(), 1e-6);
        assertTrue(route.get("costM").asDouble() > 243, "上坡 ×1.5、下坡 ×1.2，加上积水的软惩罚");
        assertEquals(List.of(puddle), ids(route.get("events")));
        assertFalse(route.get("events").get(0).get("blocking").asBoolean());
        assertEquals(List.of("STAIRS"), types(wc.get("shortest")));
        assertEquals(List.of(onStairs), ids(wc.get("avoidedEvents")));
        JsonNode first = route.get("path").get(0);
        assertEquals(x, first.get(0).asDouble(), 1e-9, "路线从起点出发");

        JsonNode vi = plan(token, from(x, LAT), to(x + 0.001, LAT), "VI", false);
        assertEquals(List.of("RAMP", "RAMP"), types(vi.get("route")), "盲道被车辆占压对视障 ×3，绕开台阶");
    }

    @Test
    @DisplayName("B 口电梯检修：轮椅改走 D 口并说明原因；拉杆箱仍从 B 口走楼梯；疑似的检修只做软惩罚")
    void stationEntranceChoice() throws Exception {
        String token = token("public1");
        double x = 100.010;
        String station = "测试站-" + UUID.randomUUID().toString().substring(0, 6);
        long o = node(x, LAT, "JUNCTION");
        long j1 = node(x + 0.002, LAT, "JUNCTION");
        long j2 = node(x + 0.004, LAT, "JUNCTION");
        long eb = node(x + 0.0025, LAT + 0.0003, "METRO_ENTRANCE");
        long ed = node(x + 0.0045, LAT + 0.0003, "METRO_ENTRANCE");
        long hall = node(x + 0.0035, LAT + 0.0006, "STATION_HALL");
        edge(o, j1, "SIDEWALK", 200, 0);
        edge(j1, j2, "SIDEWALK", 200, 0);
        edge(j1, eb, "SIDEWALK", 40, 0);
        edge(j2, ed, "SIDEWALK", 40, 0);
        long elevatorB = edge(eb, hall, "ELEVATOR", 10, 0);
        edge(eb, hall, "STAIRS", 15, 0);
        edge(ed, hall, "ELEVATOR", 10, 0);
        edge(ed, hall, "STAIRS", 15, 0);
        entrance(station, "B", eb);
        entrance(station, "D", ed);

        JsonNode before = plan(token, from(x, LAT), null, "WC_M", null, station);
        assertEquals("B", before.at("/station/chosenCode").asText(), "B 口更近，电梯正常");
        assertTrue(types(before.get("route")).contains("ELEVATOR"));

        long pending = event("D01", "PENDING", 0.0, x + 0.0025, LAT + 0.0003);
        assertTrue(snapper.snap(pending, "D01"));
        assertEquals(elevatorB, edgeOf(pending), "电梯类事件优先挂到电梯边上");
        JsonNode soft = plan(token, from(x, LAT), null, "WC_M", false, station);
        JsonNode optionB = option(soft, "B");
        assertTrue(optionB.get("reachable").asBoolean(), "疑似的检修不硬阻断");
        assertTrue(optionB.get("notes").toString().contains("待确认"));
        jdbc.sql("UPDATE obstacle_event SET status = 'EXPIRED' WHERE id = :id").param("id", pending).update();

        long active = event("D01", "ACTIVE", 3.0, x + 0.0025, LAT + 0.0003);
        assertTrue(snapper.snap(active, "D01"));
        JsonNode wc = plan(token, from(x, LAT), null, "WC_M", null, station);
        assertEquals("D", wc.at("/station/chosenCode").asText(), "B 口电梯检修，轮椅改走 D 口");
        String reason = wc.at("/station/reason").asText();
        assertTrue(reason.startsWith("推荐 D 口：有直梯"), reason);
        assertTrue(reason.contains("B 口无障碍电梯停用或检修（事件 #" + active + "）"), reason);
        assertFalse(option(wc, "B").get("reachable").asBoolean());
        assertEquals("D", wc.at("/station/entrances/0/code").asText(), "走得通的排前面");
        assertTrue(types(wc.get("route")).contains("ELEVATOR"));

        JsonNode lug = plan(token, from(x, LAT), null, "LUG", false, station);
        assertEquals("B", lug.at("/station/chosenCode").asText(), "拉杆箱可以走 B 口楼梯");
        assertTrue(types(lug.get("route")).contains("STAIRS"));
    }

    @Test
    @DisplayName("扶梯只能顺行；轮椅遇到扶梯和台阶走不通时说明卡在哪里，最短路上的障碍不算“避开”；输出坐标按 crs 转换")
    void escalatorAndUnreachable() throws Exception {
        String token = token("public1");
        double x = 100.020;
        long p = node(x, LAT, "JUNCTION");
        long q = node(x + 0.001, LAT, "JUNCTION");
        edge(p, q, "ESCALATOR", 30, 0);
        long stairs = edge(p, q, "STAIRS", 31, 0);

        assertEquals(List.of("ESCALATOR"), types(plan(token, from(x, LAT), to(x + 0.001, LAT), "LUG", false)
                .get("route")));
        assertEquals(List.of("STAIRS"), types(plan(token, from(x + 0.001, LAT), to(x, LAT), "LUG", false)
                .get("route")), "反方向不能坐扶梯，改走楼梯");

        JsonNode up = plan(token, from(x, LAT), to(x + 0.001, LAT), "WC_E", null);
        assertTrue(up.get("route").isNull());
        assertTrue(up.get("unreachableReason").asText().contains("扶梯 1 处"), up.get("unreachableReason").asText());
        JsonNode down = plan(token, from(x + 0.001, LAT), to(x, LAT), "WC_E", null);
        assertTrue(down.get("unreachableReason").asText().contains("台阶 1 处"), down.get("unreachableReason").asText());

        long onStairs = event("A01", "ACTIVE", 3.0, x + 0.0005, LAT);
        attach(onStairs, stairs);
        JsonNode blocked = plan(token, from(x + 0.001, LAT), to(x, LAT), "WC_E", null);
        assertTrue(blocked.get("route").isNull());
        assertEquals(List.of(onStairs), ids(blocked.at("/shortest/events")), "最短路走台阶，经过这处障碍");
        assertEquals(List.of(), ids(blocked.get("avoidedEvents")), "没有画像路线，谈不上避开");

        LngLat gp = CoordTransformer.fromWgs84(new LngLat(x, LAT), Crs.GCJ02);
        LngLat gq = CoordTransformer.fromWgs84(new LngLat(x + 0.001, LAT), Crs.GCJ02);
        Map<String, Object> body = new HashMap<>();
        body.put("from", Map.of("lng", gp.lng(), "lat", gp.lat()));
        body.put("to", Map.of("lng", gq.lng(), "lat", gq.lat()));
        body.put("profile", "LUG");
        JsonNode gcj = data(call(token, body).andExpect(status().isOk()));
        assertEquals("GCJ02", gcj.get("crs").asText());
        double lng0 = gcj.at("/route/path/0/0").asDouble();
        assertEquals(gp.lng(), lng0, 1e-6, "默认坐标系 GCJ02，输入输出都换算");
        assertNotEquals(x, lng0, 1e-6);
    }

    @Test
    @DisplayName("参数错误：离路网太远、终点二选一、没有这个站；新事件随融合通知自动吸附到路网")
    void errorsAndSnapping() throws Exception {
        String token = token("public1");
        double x = 100.030;
        long a = node(x, LAT, "JUNCTION");
        long b = node(x + 0.001, LAT, "JUNCTION");
        long ab = edge(a, b, "SIDEWALK", 96, 0);

        call(token, body(from(x + 0.01, LAT), to(x + 0.001, LAT), "WC_M", null, null))
                .andExpect(status().isBadRequest());
        call(token, body(from(x, LAT), to(x + 0.001, LAT), "WC_M", null, "某站"))
                .andExpect(status().isBadRequest());
        call(token, body(from(x, LAT), null, "WC_M", null, "不存在的站-" + UUID.randomUUID()))
                .andExpect(status().isNotFound());

        long ev = event("C01", "PENDING", 0.0, x + 0.0005, LAT + 0.00005);
        tx.executeWithoutResult(s -> publisher.publishEvent(
                new EventUpdated(ev, null, EventStatus.PENDING, 3, "C01")));
        assertEquals(ab, edgeOf(ev), "5 米外的人行道");
        double fraction = jdbc.sql("SELECT edge_fraction FROM obstacle_event WHERE id = :id").param("id", ev)
                .query(Double.class).single();
        assertEquals(0.5, fraction, 0.01);
    }

    // ---- 搭路网 ----

    private double f(String type, double slope, Double width, String surface, boolean tactile, Double kerb,
                     Boolean signal, Boolean audible, String profile, int dir) {
        return jdbc.sql("""
                        SELECT fn_edge_factor(CAST(:type AS text), CAST(:slope AS double precision),
                            CAST(:width AS double precision), CAST(:surface AS text), :tactile,
                            CAST(:kerb AS double precision), CAST(:signal AS boolean), CAST(:audible AS boolean),
                            CAST(:profile AS text), :dir)
                        """)
                .param("type", type).param("slope", slope).param("width", width).param("surface", surface)
                .param("tactile", tactile).param("kerb", kerb).param("signal", signal).param("audible", audible)
                .param("profile", profile).param("dir", dir)
                .query(Double.class).single();
    }

    private long node(double lng, double lat, String type) {
        return jdbc.sql("INSERT INTO ped_node (node_type, geom) VALUES (:t, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)) "
                        + "RETURNING id")
                .param("t", type).param("lng", lng).param("lat", lat).query(Long.class).single();
    }

    private long edge(long source, long target, String type, double length, double slope) {
        return jdbc.sql("""
                        INSERT INTO ped_edge (source, target, edge_type, length_m, slope_pct, geom)
                        SELECT :s, :t, :type, :len, :slope, ST_MakeLine(a.geom, b.geom)
                        FROM ped_node a, ped_node b WHERE a.id = :s AND b.id = :t
                        RETURNING id
                        """)
                .param("s", source).param("t", target).param("type", type).param("len", length).param("slope", slope)
                .query(Long.class).single();
    }

    private void entrance(String station, String code, long node) {
        jdbc.sql("""
                        INSERT INTO metro_entrance (station_name, entrance_code, node_id, has_elevator, source)
                        VALUES (:s, :c, :n, TRUE, 'MANUAL')
                        """)
                .param("s", station).param("c", code).param("n", node).update();
    }

    private long event(String type, String status, double logOdds, double lng, double lat) {
        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        return jdbc.sql("""
                        INSERT INTO obstacle_event (type_code, severity, status, geom, log_odds, log_odds_at,
                            first_seen_at, last_evidence_at)
                        VALUES (:type, 4, :status, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326), :lo, :t, :t, :t)
                        RETURNING id
                        """)
                .param("type", type).param("status", status).param("lng", lng).param("lat", lat)
                .param("lo", logOdds).param("t", now).query(Long.class).single();
    }

    private void attach(long eventId, long edgeId) {
        jdbc.sql("UPDATE obstacle_event SET edge_id = :e, edge_fraction = 0.5 WHERE id = :id")
                .param("e", edgeId).param("id", eventId).update();
    }

    private long edgeOf(long eventId) {
        return jdbc.sql("SELECT edge_id FROM obstacle_event WHERE id = :id").param("id", eventId)
                .query(Long.class).single();
    }

    // ---- 调接口 ----

    private static Map<String, Object> from(double lng, double lat) {
        return Map.of("lng", lng, "lat", lat);
    }

    private static Map<String, Object> to(double lng, double lat) {
        return Map.of("lng", lng, "lat", lat);
    }

    private static Map<String, Object> body(Map<String, Object> from, Map<String, Object> to, String profile,
                                            Boolean compare, String station) {
        Map<String, Object> b = new HashMap<>();
        b.put("from", from);
        if (to != null) {
            b.put("to", to);
        }
        if (station != null) {
            b.put("stationName", station);
        }
        b.put("profile", profile);
        b.put("crs", "WGS84");
        if (compare != null) {
            b.put("compare", compare);
        }
        return b;
    }

    private JsonNode plan(String token, Map<String, Object> from, Map<String, Object> to, String profile,
                          Boolean compare) throws Exception {
        return data(call(token, body(from, to, profile, compare, null)).andExpect(status().isOk()));
    }

    private JsonNode plan(String token, Map<String, Object> from, Map<String, Object> to, String profile,
                          Boolean compare, String station) throws Exception {
        return data(call(token, body(from, to, profile, compare, station)).andExpect(status().isOk()));
    }

    private ResultActions call(String token, Map<String, Object> body) throws Exception {
        return mvc.perform(post("/api/v1/routes/plan").header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)));
    }

    private JsonNode data(ResultActions result) throws Exception {
        return mapper.readTree(result.andReturn().getResponse().getContentAsString()).get("data");
    }

    private static List<String> types(JsonNode route) {
        List<String> out = new ArrayList<>();
        for (JsonNode s : route.get("segments")) {
            out.add(s.get("edgeType").asText());
        }
        return out;
    }

    private static List<Long> ids(JsonNode events) {
        List<Long> out = new ArrayList<>();
        for (JsonNode e : events) {
            out.add(e.get("eventId").asLong());
        }
        return out;
    }

    private static JsonNode option(JsonNode plan, String code) {
        for (JsonNode o : plan.at("/station/entrances")) {
            if (code.equals(o.get("code").asText())) {
                return o;
            }
        }
        throw new AssertionError("没有出入口 " + code);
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
