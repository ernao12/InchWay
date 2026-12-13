package com.inchway.server.stats;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.RequiresDatabase;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 统计看板的口径（FR-W06）。数据直接写进表里，时间可控；测试库里还有别的测试留下的数据，
 * 所以事件和上报类指标比较前后差值，工单类指标用新建的处置单位隔离，蜂窝用远离其他测试的坐标（乌鲁木齐附近的公开坐标）。
 */
@RequiresDatabase
class StatsDbTest extends AbstractDbTest {

    private static final double LNG = 87.60;
    private static final double LAT = 43.80;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private Clock clock;

    @Test
    @DisplayName("KPI 与趋势：今日上报只算已提交的，初筛通过率不算识别失败的；工单指标按单位隔离，处置单位账号固定看本单位")
    void kpiAndTrend() throws Exception {
        String operator = token("operator");
        Instant now = clock.instant();
        long org = jdbc.sql("INSERT INTO sys_org (name, org_type) VALUES (:n, 'MUNICIPAL') RETURNING id")
                .param("n", "统计测试单位-" + UUID.randomUUID().toString().substring(0, 8)).query(Long.class).single();
        JsonNode before = data(call(operator, get("/api/v1/admin/stats/kpi").param("orgId", String.valueOf(org))));

        event("A01", "ACTIVE", 3, LNG + 0.5, LAT, now, null, 0);
        event("A02", "ACTIVE", 3, LNG + 0.5, LAT, now, null, 0);
        event("A04", "PENDING", 3, LNG + 0.5, LAT, now, null, 0);
        long user = jdbc.sql("SELECT id FROM sys_user WHERE username = 'public1'").query(Long.class).single();
        report(user, "SUBMITTED", "{\"obstaclePresent\": true}", 0.9, now);
        report(user, "MERGED", "{\"obstaclePresent\": false}", 0.2, now);
        report(user, "IN_REVIEW", "{\"failed\": true}", null, now);
        report(user, "AI_DONE", "{\"obstaclePresent\": true}", 0.9, now);

        Duration h = Duration.ofHours(1);
        order(org, "CLOSED", now.minus(h.multipliedBy(10)), now.minus(h.multipliedBy(2)), now.minus(h.multipliedBy(4)));
        order(org, "CLOSED", now.minus(h.multipliedBy(30)), now.minus(h.multipliedBy(20)), now.minus(h.multipliedBy(5)));
        order(org, "CLOSED", now.minus(Duration.ofDays(41)), now.minus(Duration.ofDays(40)), now.minus(Duration.ofDays(40)));
        order(org, "PROCESSING", now.minus(h.multipliedBy(30)), now.minus(h), null);
        order(org, "DISPATCHED", now.minus(h), now.plus(h.multipliedBy(5)), null);
        order(org, "CANCELLED", now.minus(h.multipliedBy(30)), now.minus(h.multipliedBy(20)), null);

        JsonNode k = data(call(operator, get("/api/v1/admin/stats/kpi").param("orgId", String.valueOf(org))));
        assertEquals(30, k.get("days").asInt());
        assertEquals(2, k.get("activeEvents").asLong() - before.get("activeEvents").asLong());
        assertEquals(1, k.get("pendingEvents").asLong() - before.get("pendingEvents").asLong());
        assertEquals(3, k.get("reportsToday").asLong() - before.get("reportsToday").asLong(), "草稿不算上报");
        assertEquals(2, k.get("aiScreened").asLong() - before.get("aiScreened").asLong(), "识别失败的不进分母");
        assertEquals(1, k.get("aiPassed").asLong() - before.get("aiPassed").asLong());
        assertEquals(org, k.get("orgId").asLong());
        assertEquals(2, k.get("ordersClosed").asLong(), "40 天前办结的不在 30 天窗口里");
        assertEquals(1, k.get("ordersOnTime").asLong());
        assertEquals(0.5, k.get("onTimeRate").asDouble(), 1e-9);
        assertEquals((6 + 25) / 2.0, k.get("avgHandlingHours").asDouble(), 1e-6);
        assertEquals(2, k.get("ordersOpen").asLong(), "已取消的不算未办结");
        assertEquals(1, k.get("ordersOverdue").asLong());
        assertTrue(before.get("onTimeRate").isNull(), "新单位还没有办结的工单，及时率为 null");

        JsonNode trend = data(call(operator, get("/api/v1/admin/stats/trend")
                .param("days", "7").param("orgId", String.valueOf(org))));
        assertEquals(7, trend.size());
        assertEquals(OffsetDateTime.ofInstant(now, ZoneOffset.ofHours(8)).toLocalDate().toString(),
                trend.get(6).get("day").asText(), "最后一天是北京时间的今天");
        long closed = 0;
        long onTime = 0;
        for (JsonNode d : trend) {
            closed += d.get("ordersClosed").asLong();
            onTime += d.get("ordersOnTime").asLong();
        }
        assertEquals(2, closed);
        assertEquals(1, onTime);
        assertTrue(trend.get(6).get("reports").asLong() >= 3);

        String handler = token("handler-city");
        long handlerOrg = jdbc.sql("SELECT org_id FROM sys_user WHERE username = 'handler-city'")
                .query(Long.class).single();
        JsonNode scoped = data(call(handler, get("/api/v1/admin/stats/kpi").param("orgId", String.valueOf(org))));
        assertEquals(handlerOrg, scoped.get("orgId").asLong(), "处置单位账号忽略 orgId，只看本单位");

        mvc.perform(get("/api/v1/admin/stats/kpi").param("days", "0").header("Authorization", operator))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("类型分布：窗口内首次发现、不含被驳回的，按数量降序")
    void typeDistribution() throws Exception {
        String operator = token("operator");
        Instant now = clock.instant();
        long before = typeCount(data(call(operator, get("/api/v1/admin/stats/types"))), "C03");
        event("C03", "ACTIVE", 2, LNG + 0.5, LAT, now.minus(Duration.ofDays(1)), null, 0);
        event("C03", "EXPIRED", 2, LNG + 0.5, LAT, now.minus(Duration.ofDays(2)), null, 0);
        event("C03", "REJECTED", 2, LNG + 0.5, LAT, now.minus(Duration.ofDays(1)), null, 0);
        event("C03", "ACTIVE", 2, LNG + 0.5, LAT, now.minus(Duration.ofDays(40)), null, 0);

        JsonNode types = data(call(operator, get("/api/v1/admin/stats/types")));
        assertEquals(2, typeCount(types, "C03") - before);
        for (int i = 1; i < types.size(); i++) {
            assertTrue(types.get(i - 1).get("count").asLong() >= types.get(i).get("count").asLong(), "按数量降序");
        }
    }

    @Test
    @DisplayName("蜂窝：同一格子里的事件合并计数、权重大的排前面；只算活事件；顶点按 crs 返回")
    void hexAggregation() throws Exception {
        String operator = token("operator");
        Instant now = clock.instant();
        event("A01", "ACTIVE", 4, LNG, LAT, now, null, 0);
        event("A02", "ACTIVE", 4, LNG, LAT, now, null, 0);
        event("A01", "ACTIVE", 3, LNG + 0.03, LAT, now, null, 0);
        event("A01", "EXPIRED", 5, LNG + 0.03, LAT + 0.01, now, null, 0);
        String bbox = (LNG - 0.05) + "," + (LAT - 0.05) + "," + (LNG + 0.05) + "," + (LAT + 0.05);

        JsonNode hex = data(call(operator, get("/api/v1/admin/stats/hex")
                .param("bbox", bbox).param("sizeM", "200").param("crs", "WGS84")));
        JsonNode cells = hex.get("cells");
        assertEquals(2, cells.size(), "失效的事件不算");
        assertEquals(2, cells.get(0).get("count").asLong());
        assertEquals(1, cells.get(1).get("count").asLong());
        assertTrue(cells.get(0).get("weight").asDouble() > cells.get(1).get("weight").asDouble());
        assertEquals(cells.get(0).get("weight").asDouble(), hex.get("maxWeight").asDouble(), 1e-12);
        JsonNode ring = cells.get(0).get("ring");
        assertEquals(7, ring.size(), "六个顶点加上首尾重复的一个");
        assertEquals(ring.get(0), ring.get(6));
        assertTrue(contains(ring, LNG, LAT), "格子包含它统计的事件");
        double widthM = (maxX(ring) - minX(ring)) * 111_320 * Math.cos(Math.toRadians(LAT));
        assertEquals(400, widthM, 5, "边长 200 米的六边形宽 400 米（地面距离）");

        JsonNode gcj = data(call(operator, get("/api/v1/admin/stats/hex")
                .param("bbox", bbox).param("sizeM", "200").param("crs", "GCJ02")));
        JsonNode gcjRing = gcj.get("cells").get(0).get("ring");
        assertNotEquals(ring.get(0).get(0).asDouble(), gcjRing.get(0).get(0).asDouble());
        assertEquals(ring.get(0).get(0).asDouble(), gcjRing.get(0).get(0).asDouble(), 0.01);

        mvc.perform(get("/api/v1/admin/stats/hex").param("bbox", bbox).param("sizeM", "10")
                        .header("Authorization", operator))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("反复点位榜：复发次数 ≥ 2，每条复发链只列最新的事件")
    void recurrentPoints() throws Exception {
        String operator = token("operator");
        Instant now = clock.instant();
        long e1 = event("B04", "EXPIRED", 4, LNG + 0.2, LAT, now.minus(Duration.ofDays(60)), null, 0);
        long e2 = event("B04", "EXPIRED", 4, LNG + 0.2, LAT, now.minus(Duration.ofDays(40)), e1, 1);
        long e3 = event("B04", "RESOLVED", 4, LNG + 0.2, LAT, now.minus(Duration.ofDays(20)), e2, 2);
        long e4 = event("B04", "ACTIVE", 4, LNG + 0.2, LAT, now.minus(Duration.ofDays(1)), e3, 3);

        JsonNode list = data(call(operator, get("/api/v1/admin/stats/recurrent")
                .param("limit", "100").param("crs", "WGS84")));
        List<Long> ids = new ArrayList<>();
        for (JsonNode p : list) {
            ids.add(p.get("eventId").asLong());
            assertTrue(p.get("recurrenceCount").asInt() >= 2);
        }
        assertTrue(ids.contains(e4));
        assertFalse(ids.contains(e3), "有后继事件的不是链上最新的");
        JsonNode top = list.get(ids.indexOf(e4));
        assertEquals(3, top.get("recurrenceCount").asInt());
        assertEquals(LNG + 0.2, top.get("lng").asDouble(), 1e-9);
        assertEquals("ACTIVE", top.get("status").asText());
    }

    @Test
    @DisplayName("合规统计：整改率按工单验收证据算；复发率只算整改满 30 天的，30 天内同一位置复发才算")
    void compliance() throws Exception {
        String operator = token("operator");
        Instant now = clock.instant();
        JsonNode before = group(data(call(operator, get("/api/v1/admin/stats/compliance"))), "TACTILE");
        double lng = LNG + 0.3;

        long p1 = event("A03", "RESOLVED", 3, lng, LAT, days(now, 60), null, 0);
        rectified(p1, days(now, 50));
        event("A03", "EXPIRED", 3, lng, LAT, days(now, 40), p1, 1);           // 整改后 10 天复发
        long p2 = event("A05", "RESOLVED", 4, lng, LAT + 0.01, days(now, 60), null, 0);
        rectified(p2, days(now, 45));                                         // 满 30 天没复发
        long p3 = event("A03", "RESOLVED", 3, lng, LAT + 0.02, days(now, 20), null, 0);
        rectified(p3, days(now, 10));                                         // 观察期不满
        event("A05", "ACTIVE", 4, lng, LAT + 0.03, days(now, 5), null, 0);
        event("A03", "REJECTED", 3, lng, LAT + 0.04, days(now, 5), null, 0);
        long p6 = event("A03", "RESOLVED", 3, lng, LAT + 0.05, days(now, 100), null, 0);
        rectified(p6, days(now, 95));                                         // 不在 90 天窗口里
        long p7 = event("A03", "RESOLVED", 3, lng, LAT + 0.06, days(now, 80), null, 0);
        rectified(p7, days(now, 75));
        event("A03", "EXPIRED", 3, lng, LAT + 0.06, days(now, 30), p7, 1);    // 整改后 45 天才复发，不算

        JsonNode rows = data(call(operator, get("/api/v1/admin/stats/compliance")));
        assertEquals(3, rows.size());
        JsonNode t = group(rows, "TACTILE");
        assertEquals("盲道连续性", t.get("label").asText());
        assertEquals(7, delta(t, before, "problems"));
        assertEquals(1, delta(t, before, "open"));
        assertEquals(4, delta(t, before, "rectified"));
        assertEquals(3, delta(t, before, "observed"));
        assertEquals(1, delta(t, before, "recurred"));
        assertEquals(List.of("B01", "B02", "B03", "B04"),
                mapper.convertValue(group(rows, "RAMP").get("typeCodes"), List.class));
        assertEquals("电梯", group(rows, "ELEVATOR").get("label").asText());
    }

    // ---- 造数据 ----

    private long event(String type, String status, int severity, double lng, double lat, Instant firstSeen,
                       Long previous, int recurrence) {
        return jdbc.sql("""
                        INSERT INTO obstacle_event (type_code, severity, status, geom, log_odds, log_odds_at,
                            first_seen_at, last_evidence_at, previous_event_id, recurrence_count)
                        VALUES (:type, :severity, :status, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326), 2.0, :t,
                            :t, :t, :previous, :recurrence)
                        RETURNING id
                        """)
                .param("type", type).param("severity", severity).param("status", status)
                .param("lng", lng).param("lat", lat).param("t", odt(firstSeen))
                .param("previous", previous).param("recurrence", recurrence)
                .query(Long.class).single();
    }

    private void rectified(long eventId, Instant at) {
        jdbc.sql("""
                        INSERT INTO obstacle_evidence (event_id, kind, delta_log_odds, log_odds_after, status_after,
                            created_at)
                        VALUES (:id, 'ORDER_RESOLVED', -5, -3, 'RESOLVED', :t)
                        """)
                .param("id", eventId).param("t", odt(at)).update();
    }

    private void report(long userId, String status, String aiResult, Double aiProb, Instant createdAt) {
        jdbc.sql("""
                        INSERT INTO obstacle_report (user_id, status, geom, ai_result, ai_prob, created_at)
                        VALUES (:user, :status, ST_SetSRID(ST_MakePoint(:lng, :lat), 4326), CAST(:ai AS jsonb),
                            :prob, :t)
                        """)
                .param("user", userId).param("status", status).param("lng", LNG + 0.5).param("lat", LAT)
                .param("ai", aiResult).param("prob", aiProb).param("t", odt(createdAt)).update();
    }

    private void order(long orgId, String status, Instant createdAt, Instant deadline, Instant closedAt) {
        long eventId = event("A01", "EXPIRED", 3, LNG + 0.5, LAT, createdAt, null, 0);
        jdbc.sql("""
                        INSERT INTO work_order (event_id, org_id, status, severity, sla_deadline, closed_at, created_at)
                        VALUES (:event, :org, :status, 3, :deadline, :closed, :created)
                        """)
                .param("event", eventId).param("org", orgId).param("status", status)
                .param("deadline", odt(deadline)).param("closed", closedAt == null ? null : odt(closedAt))
                .param("created", odt(createdAt)).update();
    }

    // ---- 断言辅助 ----

    private static long typeCount(JsonNode types, String code) {
        for (JsonNode t : types) {
            if (code.equals(t.get("typeCode").asText())) {
                return t.get("count").asLong();
            }
        }
        return 0;
    }

    private static JsonNode group(JsonNode rows, String group) {
        for (JsonNode r : rows) {
            if (group.equals(r.get("group").asText())) {
                return r;
            }
        }
        throw new AssertionError("没有统计组 " + group);
    }

    private static long delta(JsonNode after, JsonNode before, String field) {
        return after.get(field).asLong() - before.get(field).asLong();
    }

    /** 射线法判断点是否在多边形里。 */
    private static boolean contains(JsonNode ring, double x, double y) {
        boolean inside = false;
        for (int i = 0, j = ring.size() - 1; i < ring.size(); j = i++) {
            double xi = ring.get(i).get(0).asDouble();
            double yi = ring.get(i).get(1).asDouble();
            double xj = ring.get(j).get(0).asDouble();
            double yj = ring.get(j).get(1).asDouble();
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) {
                inside = !inside;
            }
        }
        return inside;
    }

    private static double minX(JsonNode ring) {
        double m = Double.MAX_VALUE;
        for (JsonNode p : ring) {
            m = Math.min(m, p.get(0).asDouble());
        }
        return m;
    }

    private static double maxX(JsonNode ring) {
        double m = -Double.MAX_VALUE;
        for (JsonNode p : ring) {
            m = Math.max(m, p.get(0).asDouble());
        }
        return m;
    }

    private static Instant days(Instant now, int days) {
        return now.minus(Duration.ofDays(days));
    }

    private static OffsetDateTime odt(Instant t) {
        return OffsetDateTime.ofInstant(t, ZoneOffset.UTC);
    }

    private JsonNode call(String token, MockHttpServletRequestBuilder request) throws Exception {
        String body = mvc.perform(request.header("Authorization", token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(body);
    }

    private static JsonNode data(JsonNode envelope) {
        return envelope.get("data");
    }

    private String token(String username) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("username", username, "password", DEMO_PASSWORD))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return "Bearer " + mapper.readTree(body).at("/data/token").asText();
    }
}
