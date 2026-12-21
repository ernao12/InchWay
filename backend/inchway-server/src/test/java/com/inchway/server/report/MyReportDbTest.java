package com.inchway.server.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inchway.fusion.FusionEngine;
import com.inchway.server.obstacle.EventRepository;
import com.inchway.server.obstacle.TransitionScheduler;
import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.RequiresDatabase;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 我的上报（FR-U04）：帮助路线绕开障碍的次数、状态时间线。
 *
 * <p>路网在测试库里手搭，放在经度 102°（远离其他测试）。时间线测试的上报人用现建的账号：
 * 复核通过和验收通过会改上报人的信誉，别的测试按演示账号原来的信誉断言可信度。
 */
@RequiresDatabase
class MyReportDbTest extends AbstractDbTest {

    private static final double LAT = 30.0;
    private static final String CITY_ORG = "演示市政处置中心";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private Clock clock;

    @Autowired
    private EventRepository events;

    @Autowired
    private FusionEngine engine;

    @Autowired
    private TransactionTemplate tx;

    @Autowired
    private ApplicationEventPublisher publisher;

    @Test
    @DisplayName("绕行次数：别人的路线因为我上报的障碍改了道才算；同一人一小时内只算一次；自己规划不算；本来就不走那里的画像不算")
    void detourCounts() throws Exception {
        String alice = token("public1");
        String bob = token("public2");
        String vol = token("volunteer1");
        for (String t : List.of(alice, bob, vol)) {
            mvc.perform(put("/api/v1/me/consents/PROFILE").header("Authorization", t)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"policyVersion\":\"v1\"}"))
                    .andExpect(status().isOk());
        }
        double x = 102.000;
        long a = node(x, LAT);
        long b = node(x + 0.001, LAT);
        long c = node(x + 0.0005, LAT + 0.0006);
        long stairs = edge(a, b, "STAIRS", 100, 0);
        edge(a, c, "RAMP", 90, 6);
        edge(c, b, "RAMP", 90, -6);
        JsonNode before = summary(alice);

        long reportId = report(alice, x + 0.0005, LAT, "A01", 3);
        long eventId = eventOf(reportId);
        assertEquals(stairs, jdbc.sql("SELECT edge_id FROM obstacle_event WHERE id = :id").param("id", eventId)
                .query(Long.class).single(), "障碍吸附到台阶上");
        assertEquals(before.get("reportCount").asLong() + 1, summary(alice).get("reportCount").asLong());
        assertEquals(0, detours(alice, reportId));

        JsonNode viBob = plan(bob, x, x + 0.001, "VI");
        assertEquals(List.of("RAMP", "RAMP"), types(viBob.get("route")), "疑似的盲道占压对视障也有软惩罚，改走坡道");
        assertEquals(1, detours(alice, reportId));
        plan(bob, x, x + 0.001, "VI");
        assertEquals(1, detours(alice, reportId), "同一人一小时内对同一处障碍只算一次");
        plan(alice, x, x + 0.001, "VI");
        assertEquals(1, detours(alice, reportId), "上报人自己规划路线不算");
        assertEquals(List.of("RAMP", "RAMP"), types(plan(vol, x, x + 0.001, "WC_M").get("route")));
        assertEquals(1, detours(alice, reportId), "轮椅本来就不走台阶，不算绕行");
        plan(vol, x, x + 0.001, "VI");
        assertEquals(2, detours(alice, reportId));

        assertEquals(before.get("detourCount").asLong() + 2, summary(alice).get("detourCount").asLong());
        assertEquals(2, timeline(alice, reportId).get("detourCount").asLong(), "时间线和列表的次数一致");
        assertEquals(2, jdbc.sql("SELECT count(*) FROM route_detour WHERE event_id = :id").param("id", eventId)
                .query(Long.class).single());
        assertEquals(0, jdbc.sql("""
                        SELECT count(*) FROM information_schema.columns
                        WHERE table_name = 'route_detour' AND column_name NOT IN ('id', 'event_id', 'profile', 'created_at')
                        """).query(Long.class).single(), "绕行记录不存规划人和起终点");
    }

    @Test
    @DisplayName("时间线：上传 → AI 初筛 → 新建事件 → 进复核 → 第二人合并后生效、自动建单 → 复核通过 → 派单 → 接单 → 整改 → 验收 → 办结；合并进来的人只看到提交之后的事")
    void timelineThroughWorkOrder() throws Exception {
        String first = newPublicUser();
        String second = newPublicUser();
        String reviewer = token("reviewer");
        String operator = token("operator");
        String handler = token("handler-city");
        double x = 102.010;

        long r1 = report(first, x, LAT, "A01", 3);
        long eventId = eventOf(r1);
        long r2 = report(second, x, LAT + 0.00003, "A01", 3);
        assertEquals(eventId, eventOf(r2), "5 米内同类型，合并");
        long taskId = jdbc.sql("SELECT id FROM review_task WHERE event_id = :e AND status = 'OPEN'")
                .param("e", eventId).query(Long.class).single();
        decide(reviewer, taskId, "APPROVE");
        long orderId = jdbc.sql("SELECT id FROM work_order WHERE event_id = :e").param("e", eventId)
                .query(Long.class).single();
        long cityOrg = jdbc.sql("SELECT id FROM sys_org WHERE name = :n").param("n", CITY_ORG)
                .query(Long.class).single();
        action(operator, orderId, "dispatch", Map.of("orgId", cityOrg, "comment", "辖区内"));
        action(handler, orderId, "accept", null);
        action(handler, orderId, "start", null);
        mvc.perform(multipart("/api/v1/admin/work-orders/" + orderId + "/rectification").file(photo())
                .param("comment", "已清理").header("Authorization", handler)).andExpect(status().isOk());
        action(reviewer, orderId, "verify", Map.of("passed", true));

        JsonNode t1 = timeline(first, r1);
        assertEquals("SUBMITTED", t1.get("status").asText());
        assertEquals(eventId, t1.get("eventId").asLong());
        assertEquals("RESOLVED", t1.get("eventStatus").asText());
        assertEquals(List.of("上传照片", "AI 初筛完成", "提交上报", "事件建立（疑似）", "事件进入人工复核", "事件生效",
                "生成整改工单", "事件复核通过", "派单", "处置单位接单", "开始整改", "整改完成，等验收", "验收通过", "整改办结"),
                titles(t1));
        assertEquals(List.of("UPLOAD", "AI", "SUBMIT", "EVENT", "REVIEW", "EVENT", "ORDER", "REVIEW", "ORDER", "ORDER",
                "ORDER", "ORDER", "ORDER", "EVENT"), stages(t1));
        assertEquals("识别为「E99 其他（需人工判定）」，有障碍的概率 80%", detail(t1, "AI 初筛完成"));
        assertEquals("新建事件 #" + eventId, detail(t1, "提交上报"));
        assertTrue(detail(t1, "事件进入人工复核").contains("选的类型和 AI 建议的不同"), detail(t1, "事件进入人工复核"));
        assertEquals("派给" + CITY_ORG, detail(t1, "派单"));
        assertTimesInOrder(t1);

        JsonNode t2 = timeline(second, r2);
        assertEquals("MERGED", t2.get("status").asText());
        assertEquals(List.of("上传照片", "AI 初筛完成", "提交上报", "事件生效", "生成整改工单", "事件复核通过", "派单",
                "处置单位接单", "开始整改", "整改完成，等验收", "验收通过", "整改办结"), titles(t2),
                "合并之前事件建立、进复核的事不展示");
        assertEquals("和附近的同类上报合并到事件 #" + eventId, detail(t2, "提交上报"));
        assertTimesInOrder(t2);

        mvc.perform(get("/api/v1/reports/" + r1 + "/timeline").header("Authorization", second))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/reports/" + r1 + "/timeline").header("Authorization", reviewer))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("时间线：衰减到失效线以下由定时任务记下“事件失效”；AI 识别失败的上报先复核，通过后才建事件")
    void timelineDecayAndAiFailed() throws Exception {
        String reporter = newPublicUser();
        String failedReporter = newPublicUser();
        String reviewer = token("reviewer");
        double x = 102.020;

        long r1 = report(reporter, x, LAT, "A01", 3);
        long eventId = eventOf(r1);
        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        jdbc.sql("UPDATE obstacle_event SET log_odds_at = :old, next_transition_at = :due WHERE id = :id")
                .param("old", now.minusDays(2)).param("due", now.minusMinutes(1)).param("id", eventId).update();
        new TransitionScheduler(events, engine, clock, tx, publisher).tick();
        JsonNode t1 = timeline(reporter, r1);
        assertEquals("EXPIRED", t1.get("eventStatus").asText(), "两天没人确认，半衰期 2 小时的占压早就失效了");
        List<String> titles = titles(t1);
        assertEquals("事件失效", titles.get(titles.size() - 1));
        List<String> changes = jdbc.sql("""
                        SELECT from_status || '>' || to_status FROM obstacle_event_status_log
                        WHERE event_id = :id AND from_status IS NOT NULL ORDER BY id
                        """).param("id", eventId).query(String.class).list();
        assertEquals(1, changes.size(), changes.toString());
        assertTrue(changes.get(0).endsWith(">EXPIRED"), "定时任务记下的失效：" + changes);

        long r2 = data(draft(failedReporter, x + 0.01, LAT, "k-" + UUID.randomUUID())).get("id").asLong();
        jdbc.sql("UPDATE obstacle_report SET status = 'AI_FAILED', ai_result = CAST(:r AS jsonb), ai_prob = NULL "
                        + "WHERE id = :id")
                .param("r", "{\"failed\":true,\"error\":\"AiUnavailableException\"}").param("id", r2).update();
        assertEquals("IN_REVIEW", submit(failedReporter, r2, Map.of("typeCode", "A01", "severity", 3))
                .get("reportStatus").asText());
        JsonNode waiting = timeline(failedReporter, r2);
        assertTrue(waiting.get("eventId").isNull());
        assertEquals(List.of("上传照片", "AI 识别失败", "提交上报", "进入人工复核"), titles(waiting));
        assertEquals("AI 识别失败，先转人工复核，通过后才参与融合", detail(waiting, "提交上报"));
        assertEquals("原因：AI 识别失败", detail(waiting, "进入人工复核"));

        long taskId = jdbc.sql("SELECT id FROM review_task WHERE report_id = :r AND target_type = 'REPORT'")
                .param("r", r2).query(Long.class).single();
        decide(reviewer, taskId, "APPROVE");
        JsonNode approved = timeline(failedReporter, r2);
        long newEvent = approved.get("eventId").asLong();
        String created = "ACTIVE".equals(jdbc.sql("SELECT to_status FROM obstacle_event_status_log "
                        + "WHERE event_id = :id AND from_status IS NULL").param("id", newEvent).query(String.class).single())
                ? "事件建立并生效" : "事件建立（疑似）";
        List<String> expected = new ArrayList<>(List.of("上传照片", "AI 识别失败", "提交上报", "进入人工复核", "复核通过",
                created));
        if (jdbc.sql("SELECT count(*) FROM work_order WHERE event_id = :id").param("id", newEvent)
                .query(Long.class).single() > 0) {
            expected.add("生成整改工单");
        }
        assertEquals(expected, titles(approved));
        assertEquals("新建事件 #" + newEvent, detail(approved, "复核通过"));
        assertTimesInOrder(approved);
    }

    // ------------------------------------------------------------------ 路网

    private long node(double lng, double lat) {
        return jdbc.sql("INSERT INTO ped_node (node_type, geom) VALUES ('JUNCTION', ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)) "
                        + "RETURNING id")
                .param("lng", lng).param("lat", lat).query(Long.class).single();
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

    private JsonNode plan(String token, double fromLng, double toLng, String profile) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("from", Map.of("lng", fromLng, "lat", LAT));
        body.put("to", Map.of("lng", toLng, "lat", LAT));
        body.put("profile", profile);
        body.put("crs", "WGS84");
        body.put("compare", false);
        return data(mvc.perform(post("/api/v1/routes/plan").header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)))
                .andExpect(status().isOk()));
    }

    private static List<String> types(JsonNode route) {
        List<String> out = new ArrayList<>();
        for (JsonNode s : route.get("segments")) {
            out.add(s.get("edgeType").asText());
        }
        return out;
    }

    // ------------------------------------------------------------------ 上报

    private long report(String token, double lng, double lat, String type, int severity) throws Exception {
        long id = data(draft(token, lng, lat, "k-" + UUID.randomUUID())).get("id").asLong();
        submit(token, id, Map.of("typeCode", type, "severity", severity));
        return id;
    }

    private ResultActions draft(String token, double lng, double lat, String key) throws Exception {
        return mvc.perform(multipart("/api/v1/reports/drafts").file(photo())
                        .param("lng", String.valueOf(lng)).param("lat", String.valueOf(lat)).param("crs", "WGS84")
                        .param("accuracy", "5")
                        .header("Authorization", token).header("Idempotency-Key", key))
                .andExpect(status().isOk());
    }

    private JsonNode submit(String token, long id, Map<String, Object> body) throws Exception {
        return data(mvc.perform(post("/api/v1/reports/" + id + "/submit").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)))
                .andExpect(status().isOk()));
    }

    private long eventOf(long reportId) {
        return jdbc.sql("SELECT event_id FROM obstacle_report WHERE id = :id").param("id", reportId)
                .query(Long.class).single();
    }

    private JsonNode summary(String token) throws Exception {
        return data(mvc.perform(get("/api/v1/reports/mine/summary").header("Authorization", token))
                .andExpect(status().isOk()));
    }

    private long detours(String token, long reportId) throws Exception {
        JsonNode page = data(mvc.perform(get("/api/v1/reports/mine").param("size", "50").header("Authorization", token))
                .andExpect(status().isOk()));
        for (JsonNode r : page.get("records")) {
            if (r.get("id").asLong() == reportId) {
                return r.get("detourCount").asLong();
            }
        }
        fail("我的上报里没有 " + reportId);
        return -1;
    }

    private JsonNode timeline(String token, long reportId) throws Exception {
        return data(mvc.perform(get("/api/v1/reports/" + reportId + "/timeline").header("Authorization", token))
                .andExpect(status().isOk()));
    }

    private static List<String> titles(JsonNode timeline) {
        List<String> out = new ArrayList<>();
        timeline.get("steps").forEach(s -> out.add(s.get("title").asText()));
        return out;
    }

    private static List<String> stages(JsonNode timeline) {
        List<String> out = new ArrayList<>();
        timeline.get("steps").forEach(s -> out.add(s.get("stage").asText()));
        return out;
    }

    private static String detail(JsonNode timeline, String title) {
        for (JsonNode s : timeline.get("steps")) {
            if (title.equals(s.get("title").asText())) {
                return s.get("detail").asText(null);
            }
        }
        fail("时间线里没有“" + title + "”");
        return null;
    }

    private static void assertTimesInOrder(JsonNode timeline) {
        OffsetDateTime prev = null;
        for (JsonNode s : timeline.get("steps")) {
            assertFalse(s.get("at").isNull(), "新数据每一步都有时刻：" + s);
            OffsetDateTime at = OffsetDateTime.parse(s.get("at").asText());
            assertTrue(prev == null || !at.isBefore(prev), "按时间先后：" + s);
            prev = at;
        }
    }

    // ------------------------------------------------------------------ 复核和工单

    private void decide(String token, long taskId, String decision) throws Exception {
        mvc.perform(post("/api/v1/admin/review-tasks/" + taskId + "/decision").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"" + decision + "\"}"))
                .andExpect(status().isOk());
    }

    private void action(String token, long orderId, String action, Map<String, Object> body) throws Exception {
        var request = post("/api/v1/admin/work-orders/" + orderId + "/" + action).header("Authorization", token);
        if (body != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body));
        }
        mvc.perform(request).andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ 工具

    /** 这个测试专用的公众账号（密码同演示账号）：信誉从新用户开始，复核、验收改了信誉也不影响别的测试。 */
    private String newPublicUser() throws Exception {
        String name = "mr-" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.sql("""
                        INSERT INTO sys_user (username, password_hash, display_name, role)
                        SELECT :name, password_hash, :name, 'PUBLIC' FROM sys_user WHERE username = 'public1'
                        """)
                .param("name", name).update();
        return token(name);
    }

    private JsonNode data(ResultActions result) throws Exception {
        return mapper.readTree(result.andReturn().getResponse().getContentAsString()).get("data");
    }

    private String token(String username) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("username", username, "password", DEMO_PASSWORD))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return "Bearer " + mapper.readTree(body).at("/data/token").asText();
    }

    private static MockMultipartFile photo() throws IOException {
        BufferedImage img = new BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return new MockMultipartFile("photo", "photo.png", "image/png", out.toByteArray());
    }
}
