package com.inchway.server.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.RequiresDatabase;
import com.inchway.server.support.RequiresObjectStorage;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 人工复核端到端（W3，FR-W03）：AI 识别失败的上报进队列、审核通过后才融合（规划 v1.14）；已融合事件的通过和驳回；
 * 合并；权限、审计和排序。复核会改上报者信誉，所以每个改信誉的测试用不同的上报账号，避免测试之间互相影响。
 * 坐标是公开的示例点（北京），与试点无关。
 */
@RequiresDatabase
@RequiresObjectStorage
class ReviewFlowDbTest extends AbstractDbTest {

    private static final double BASE_LNG = 116.50;
    private static final double BASE_LAT = 39.95;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private JdbcClient jdbc;

    @Test
    @DisplayName("AI 识别失败的上报提交后进复核队列、不融合；审核员改类后通过：建成生效事件，上报者 α + 1")
    void aiFailedReportApprovedWithRetype() throws Exception {
        String user = token("volunteer1");
        String reviewer = token("reviewer");
        long reportId = draftAndFailAi(user, BASE_LNG, BASE_LAT);

        JsonNode submitted = data(submit(user, reportId, Map.of("typeCode", "A02", "severity", 4)));
        assertEquals("IN_REVIEW", submitted.get("reportStatus").asText());
        assertTrue(submitted.get("fusion").isNull(), "审核通过前不融合");
        assertEquals(List.of("AI_FAILED", "HIGH_SEVERITY"), texts(submitted.get("reviewReasons")));
        assertEquals(0L, jdbc.sql("SELECT count(*) FROM obstacle_evidence WHERE report_id = :id")
                .param("id", reportId).query(Long.class).single());

        JsonNode task = findOpenTask(reviewer, reportId);
        assertEquals("REPORT", task.get("targetType").asText());
        assertTrue(task.get("eventId").isNull());
        long taskId = task.get("id").asLong();

        JsonNode detail = data(mvc.perform(get("/api/v1/admin/review-tasks/" + taskId).param("crs", "GCJ02")
                .header("Authorization", reviewer)).andExpect(status().isOk()));
        assertEquals("A02", detail.at("/report/userTypeCode").asText());
        assertEquals(BASE_LNG, detail.at("/report/lng").asDouble(), 1e-6, "按请求的坐标系返回");
        assertEquals("GNSS", detail.at("/report/locSource").asText(), "没在地图上校正过的是手机定位");
        assertTrue(detail.at("/report/ai/failed").asBoolean());
        assertTrue(detail.at("/report/redactedPhotoUrl").isNull(), "模拟 AI 不产出打码图");
        assertEquals("志愿者小周", detail.at("/reporter/displayName").asText());
        assertEquals(0.6, detail.at("/reporter/reliability").asDouble(), 1e-9);
        assertTrue(detail.get("event").isNull());

        JsonNode result = data(decide(reviewer, taskId, Map.of("decision", "APPROVE", "typeCode", "A01", "severity", 3))
                .andExpect(status().isOk()));
        assertEquals("SUBMITTED", result.get("reportStatus").asText());
        assertEquals("ACTIVE", result.get("eventStatus").asText());
        assertTrue(result.get("credibility").asDouble() >= 0.95, "复核通过把可信度拉到至少 0.95");
        assertEquals(4.0 / 6, result.get("reporterReliability").asDouble(), 1e-9, "α 从 3 变成 4");
        long eventId = result.get("eventId").asLong();

        Map<String, Object> event = jdbc.sql("SELECT type_code, severity, status, reporter_count FROM obstacle_event WHERE id = :id")
                .param("id", eventId).query().singleRow();
        assertEquals("A01", event.get("type_code"), "按审核员改后的类型建事件");
        assertEquals(3, ((Number) event.get("severity")).intValue());
        assertEquals(1, ((Number) event.get("reporter_count")).intValue(), "上报人照样计入");
        assertEquals(List.of("REVIEW_APPROVE", "REPORT"), jdbc.sql(
                "SELECT kind FROM obstacle_evidence WHERE event_id = :id ORDER BY id").param("id", eventId)
                .query(String.class).list(), "先加复核证据再加上报证据");
        JsonNode report = data(mvc.perform(get("/api/v1/reports/" + reportId).header("Authorization", user))
                .andExpect(status().isOk()));
        assertEquals("SUBMITTED", report.get("status").asText());
        assertEquals(eventId, report.get("eventId").asLong());

        decide(reviewer, taskId, Map.of("decision", "REJECT")).andExpect(status().isConflict());
    }

    @Test
    @DisplayName("用户改了 AI 的类型、可信度又拿不准：融合后进队列；驳回后事件变为已驳回，上报者 β + 2")
    void fusedEventRejected() throws Exception {
        String user = token("volunteer2");
        String reviewer = token("reviewer");
        double lng = BASE_LNG + 0.01;
        long reportId = data(draft(user, lng, BASE_LAT)).get("id").asLong();

        JsonNode submitted = data(submit(user, reportId, Map.of("typeCode", "C01")));
        assertEquals("SUBMITTED", submitted.get("reportStatus").asText());
        assertEquals("PENDING", submitted.at("/fusion/eventStatus").asText());
        List<String> reasons = texts(submitted.get("reviewReasons"));
        assertTrue(reasons.contains("TYPE_CHANGED") && reasons.contains("UNCERTAIN"), reasons.toString());
        long eventId = submitted.at("/fusion/eventId").asLong();

        JsonNode task = findOpenTask(reviewer, reportId);
        assertEquals("EVENT", task.get("targetType").asText());
        assertEquals(eventId, task.get("eventId").asLong());

        JsonNode result = data(decide(reviewer, task.get("id").asLong(), Map.of("decision", "REJECT"))
                .andExpect(status().isOk()));
        assertEquals("REJECTED", result.get("eventStatus").asText());
        assertEquals("REJECTED", result.get("reportStatus").asText());
        assertEquals(3.0 / 7, result.get("reporterReliability").asDouble(), 1e-9, "β 从 2 变成 4");
        assertEquals("REVIEW_REJECT", jdbc.sql(
                "SELECT kind FROM obstacle_evidence WHERE event_id = :id ORDER BY id DESC LIMIT 1")
                .param("id", eventId).query(String.class).single());

        JsonNode nearby = data(mvc.perform(get("/api/v1/events/nearby").param("lng", String.valueOf(lng))
                .param("lat", String.valueOf(BASE_LAT)).param("radius", "100").header("Authorization", user))
                .andExpect(status().isOk()));
        for (JsonNode e : nearby) {
            assertNotEquals(eventId, e.get("id").asLong(), "已驳回的事件不再出现在附近查询里");
        }
    }

    @Test
    @DisplayName("AI 识别失败的上报可以合并进审核员指定的附近事件；已融合的事件不支持合并")
    void mergeIntoNearbyEvent() throws Exception {
        // public2 建一个附近的活事件作为合并目标；不对它下结论，不影响 public2 的信誉
        String owner = token("public2");
        String user = token("assisted1");
        String reviewer = token("reviewer");
        double lng = BASE_LNG + 0.02;
        long ownerReport = data(draft(owner, lng, BASE_LAT)).get("id").asLong();
        long targetEvent = data(submit(owner, ownerReport, Map.of("typeCode", "E99"))).at("/fusion/eventId").asLong();

        long reportId = draftAndFailAi(user, lng + 0.0001, BASE_LAT);
        data(submit(user, reportId, Map.of("typeCode", "B01")));
        long taskId = findOpenTask(reviewer, reportId).get("id").asLong();

        JsonNode detail = data(mvc.perform(get("/api/v1/admin/review-tasks/" + taskId)
                .header("Authorization", reviewer)).andExpect(status().isOk()));
        boolean listed = false;
        for (JsonNode c : detail.get("candidates")) {
            if (c.get("id").asLong() == targetEvent) {
                listed = true;
                assertTrue(c.get("distanceM").asDouble() < 50);
                assertEquals(lng, c.get("lng").asDouble(), 1e-6, "候选坐标按请求的坐标系（默认 GCJ02）返回");
                assertEquals(BASE_LAT, c.get("lat").asDouble(), 1e-6);
            }
        }
        assertTrue(listed, "附近的活事件出现在候选里");

        decide(reviewer, taskId, Map.of("decision", "MERGE")).andExpect(status().isBadRequest());
        JsonNode result = data(decide(reviewer, taskId, Map.of("decision", "MERGE", "mergeIntoEventId", targetEvent))
                .andExpect(status().isOk()));
        assertEquals("MERGED", result.get("reportStatus").asText());
        assertEquals(targetEvent, result.get("eventId").asLong());
        assertEquals("ACTIVE", result.get("eventStatus").asText());

        JsonNode ownerTask = findOpenTask(reviewer, ownerReport);
        assertEquals("EVENT", ownerTask.get("targetType").asText(), "public2 那条融合后可信度拿不准，进了 EVENT 类任务");
        decide(reviewer, ownerTask.get("id").asLong(), Map.of("decision", "MERGE", "mergeIntoEventId", targetEvent))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("只有审核员、运营、超级管理员能复核；看原图记审计；任务不存在返回 404")
    void permissionsAndAudit() throws Exception {
        String user = token("public2");
        String reviewer = token("reviewer");
        long reportId = draftAndFailAi(user, BASE_LNG + 0.03, BASE_LAT);
        data(submit(user, reportId, Map.of("typeCode", "D01")));
        long taskId = findOpenTask(reviewer, reportId).get("id").asLong();

        mvc.perform(get("/api/v1/admin/review-tasks").header("Authorization", token("handler-city")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/admin/review-tasks").header("Authorization", user)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/admin/review-tasks").header("Authorization", token("operator")))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/admin/review-tasks/999999999").header("Authorization", reviewer))
                .andExpect(status().isNotFound());

        JsonNode photo = data(mvc.perform(get("/api/v1/admin/review-tasks/" + taskId + "/original-photo")
                .header("Authorization", reviewer)).andExpect(status().isOk()));
        assertTrue(photo.get("url").asText().startsWith("http"));
        long reviewerId = jdbc.sql("SELECT id FROM sys_user WHERE username = 'reviewer'").query(Long.class).single();
        assertEquals(1L, jdbc.sql("""
                        SELECT count(*) FROM audit_log
                        WHERE action = 'VIEW_ORIGINAL_PHOTO' AND target_type = 'REPORT' AND target_id = :reportId
                          AND operator_id = :userId AND ip IS NOT NULL
                        """)
                .param("reportId", reportId).param("userId", reviewerId).query(Long.class).single());
    }

    @Test
    @DisplayName("队列按优先级排序：严重度 5 的识别失败上报排在严重度 2 的待确认事件前面")
    void queueOrderedByPriority() throws Exception {
        String user = token("public2");
        long low = data(draft(user, BASE_LNG + 0.04, BASE_LAT)).get("id").asLong();
        data(submit(user, low, Map.of("typeCode", "E99", "severity", 2)));
        long high = draftAndFailAi(user, BASE_LNG + 0.05, BASE_LAT);
        data(submit(user, high, Map.of("typeCode", "B01", "severity", 5)));

        JsonNode records = queue(token("operator"));
        int highIndex = indexOf(records, high);
        int lowIndex = indexOf(records, low);
        assertTrue(highIndex >= 0 && lowIndex >= 0, "两条都在队列里");
        assertTrue(highIndex < lowIndex, "优先级 5 × 1 排在 2 × 0.8 前面");
        for (int i = 1; i < records.size(); i++) {
            assertTrue(records.get(i - 1).get("priority").asDouble() >= records.get(i).get("priority").asDouble());
        }
    }

    // ------------------------------------------------------------------ 工具

    /** 测试里 AI 用模拟模式（总是成功），建好草稿后直接改成识别失败的样子。 */
    private long draftAndFailAi(String token, double lng, double lat) throws Exception {
        long id = data(draft(token, lng, lat)).get("id").asLong();
        jdbc.sql("UPDATE obstacle_report SET status = 'AI_FAILED', ai_result = CAST(:r AS jsonb), ai_prob = NULL WHERE id = :id")
                .param("r", "{\"failed\":true,\"error\":\"AiUnavailableException\"}").param("id", id)
                .update();
        return id;
    }

    private JsonNode queue(String token) throws Exception {
        return data(mvc.perform(get("/api/v1/admin/review-tasks").param("size", "100").header("Authorization", token))
                .andExpect(status().isOk())).get("records");
    }

    private JsonNode findOpenTask(String token, long reportId) throws Exception {
        JsonNode records = queue(token);
        int i = indexOf(records, reportId);
        if (i < 0) {
            fail("队列里没有上报 " + reportId + " 的任务");
        }
        return records.get(i);
    }

    private static int indexOf(JsonNode records, long reportId) {
        for (int i = 0; i < records.size(); i++) {
            if (records.get(i).get("reportId").asLong() == reportId) {
                return i;
            }
        }
        return -1;
    }

    private ResultActions draft(String token, double lng, double lat) throws Exception {
        return mvc.perform(multipart("/api/v1/reports/drafts").file(photo())
                .param("lng", String.valueOf(lng)).param("lat", String.valueOf(lat)).param("crs", "GCJ02")
                .param("accuracy", "5")
                .header("Authorization", token).header("Idempotency-Key", "k-" + UUID.randomUUID()));
    }

    private ResultActions submit(String token, long id, Map<String, Object> body) throws Exception {
        return mvc.perform(post("/api/v1/reports/" + id + "/submit").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)))
                .andExpect(status().isOk());
    }

    private ResultActions decide(String token, long taskId, Map<String, Object> body) throws Exception {
        return mvc.perform(post("/api/v1/admin/review-tasks/" + taskId + "/decision").header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)));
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

    private static List<String> texts(JsonNode array) {
        List<String> list = new ArrayList<>();
        array.forEach(n -> list.add(n.asText()));
        return list;
    }

    private static MockMultipartFile photo() throws IOException {
        BufferedImage img = new BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return new MockMultipartFile("photo", "photo.png", "image/png", out.toByteArray());
    }
}
