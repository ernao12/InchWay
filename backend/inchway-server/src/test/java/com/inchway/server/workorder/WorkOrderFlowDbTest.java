package com.inchway.server.workorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import java.time.Duration;
import java.time.OffsetDateTime;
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
 * 工单闭环端到端（FR-W05）。上报人用 admin、assisted1：验收通过会给上报人记“被证实”，
 * 其他测试依赖 public1、public2、volunteer1、volunteer2 的信誉，不能共用。坐标是公开的示例点（北京），与试点无关。
 */
@RequiresDatabase
@RequiresObjectStorage
class WorkOrderFlowDbTest extends AbstractDbTest {

    private static final double BASE_LNG = 116.80;
    private static final double BASE_LAT = 40.01;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private JdbcClient jdbc;

    @Test
    @DisplayName("事件生效自动建单 → 运营派单 → 处置单位接单、处置、整改 → 验收不通过再整改 → 验收通过：事件转为已处置，上报人 α + 1")
    void fullLifecycle() throws Exception {
        String reporterA = token("admin");
        String reporterB = token("assisted1");
        String operator = token("operator");
        String handler = token("handler-city");
        String otherHandler = token("handler-estate");
        String reviewer = token("reviewer");

        long r1 = data(draft(reporterA, BASE_LNG, BASE_LAT)).get("id").asLong();
        long eventId = data(submit(reporterA, r1, Map.of("typeCode", "A01"))).at("/fusion/eventId").asLong();
        long r2 = data(draft(reporterB, BASE_LNG, BASE_LAT + 0.00003)).get("id").asLong();
        JsonNode second = data(submit(reporterB, r2, Map.of("typeCode", "A01")));
        assertEquals("ACTIVE", second.at("/fusion/eventStatus").asText(), "两人上报后生效");

        JsonNode order = findOrder(operator, eventId);
        assertEquals("TO_DISPATCH", order.get("status").asText(), "测试库的组织没有责任区，等手动派单");
        assertTrue(order.get("orgId").isNull());
        Duration sla = Duration.between(OffsetDateTime.parse(order.get("createdAt").asText()),
                OffsetDateTime.parse(order.get("slaDeadline").asText()));
        assertEquals(Duration.ofHours(72), sla, "A01 默认 3 级，时限 72 小时");
        assertFalse(order.get("overdue").asBoolean());
        long orderId = order.get("id").asLong();

        mvc.perform(get("/api/v1/admin/work-orders/" + orderId).header("Authorization", handler))
                .andExpect(status().isForbidden());
        long cityOrg = jdbc.sql("SELECT id FROM sys_org WHERE name = '演示市政处置中心'").query(Long.class).single();
        mvc.perform(post("/api/v1/admin/work-orders/" + orderId + "/dispatch").header("Authorization", handler)
                .contentType(MediaType.APPLICATION_JSON).content("{\"orgId\":" + cityOrg + "}"))
                .andExpect(status().isForbidden());
        JsonNode dispatched = data(action(operator, orderId, "dispatch", Map.of("orgId", cityOrg, "comment", "辖区内")));
        assertEquals("DISPATCHED", dispatched.get("status").asText());
        assertEquals("演示市政处置中心", dispatched.get("orgName").asText());

        mvc.perform(get("/api/v1/admin/work-orders/" + orderId).header("Authorization", otherHandler))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/admin/work-orders/" + orderId + "/accept").header("Authorization", otherHandler))
                .andExpect(status().isForbidden());
        JsonNode detail = data(mvc.perform(get("/api/v1/admin/work-orders/" + orderId)
                .header("Authorization", handler)).andExpect(status().isOk()));
        assertEquals(List.of("ACCEPT", "RETURN"), texts(detail.get("allowedActions")));

        assertEquals("ACCEPTED", data(action(handler, orderId, "accept", null)).get("status").asText());
        assertEquals("PROCESSING", data(action(handler, orderId, "start", null)).get("status").asText());
        mvc.perform(post("/api/v1/admin/work-orders/" + orderId + "/verify").header("Authorization", reviewer)
                .contentType(MediaType.APPLICATION_JSON).content("{\"passed\":true}"))
                .andExpect(status().isConflict());
        assertEquals("TO_VERIFY", data(rectify(handler, orderId, "已清理")).get("status").asText());
        assertEquals("PROCESSING", data(action(reviewer, orderId, "verify",
                Map.of("passed", false, "comment", "照片看不清"))).get("status").asText());
        assertEquals("TO_VERIFY", data(rectify(handler, orderId, "重新拍了一张")).get("status").asText());

        double alphaBefore = alpha("admin");
        JsonNode closed = data(action(reviewer, orderId, "verify", Map.of("passed", true)));
        assertEquals("CLOSED", closed.get("status").asText());
        assertFalse(closed.get("closedAt").isNull());
        assertEquals("RESOLVED", jdbc.sql("SELECT status FROM obstacle_event WHERE id = :id").param("id", eventId)
                .query(String.class).single(), "验收通过后事件转为已处置");
        assertEquals("ORDER_RESOLVED", jdbc.sql("SELECT kind FROM obstacle_evidence WHERE event_id = :id ORDER BY id DESC LIMIT 1")
                .param("id", eventId).query(String.class).single());
        assertEquals(alphaBefore + 1, alpha("admin"), 1e-9, "上报人记一次被证实");

        JsonNode finalDetail = data(mvc.perform(get("/api/v1/admin/work-orders/" + orderId)
                .header("Authorization", operator)).andExpect(status().isOk()));
        List<String> actions = new ArrayList<>();
        int photos = 0;
        for (JsonNode log : finalDetail.get("logs")) {
            actions.add(log.get("action").asText());
            if (!log.get("photoUrl").isNull()) {
                photos++;
            }
        }
        assertEquals(List.of("CREATE", "DISPATCH", "ACCEPT", "START", "RECTIFY", "VERIFY_FAIL", "RECTIFY", "VERIFY_PASS"),
                actions);
        assertEquals(2, photos, "两次整改照片都能看到");
        assertTrue(finalDetail.get("allowedActions").isEmpty());
        mvc.perform(post("/api/v1/admin/work-orders/" + orderId + "/accept").header("Authorization", handler))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("复核通过使事件生效也会建单；处置单位可以退回；事件被驳回时还没接单的工单自动取消")
    void returnAndAutoCancel() throws Exception {
        String reporter = token("admin");
        String operator = token("operator");
        String handler = token("handler-city");
        String reviewer = token("reviewer");
        double lng = BASE_LNG + 0.01;

        long r1 = data(draft(reporter, lng, BASE_LAT)).get("id").asLong();
        long eventId = data(submit(reporter, r1, Map.of("typeCode", "A01"))).at("/fusion/eventId").asLong();
        decide(reviewer, findTask(reviewer, r1), "APPROVE");
        JsonNode order = findOrder(operator, eventId);
        assertEquals("TO_DISPATCH", order.get("status").asText(), "复核通过后事件生效，自动建单");
        long orderId = order.get("id").asLong();

        long cityOrg = jdbc.sql("SELECT id FROM sys_org WHERE name = '演示市政处置中心'").query(Long.class).single();
        action(operator, orderId, "dispatch", Map.of("orgId", cityOrg));
        mvc.perform(post("/api/v1/admin/work-orders/" + orderId + "/return").header("Authorization", handler)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
        JsonNode returned = data(action(handler, orderId, "return", Map.of("comment", "不在本单位辖区")));
        assertEquals("TO_DISPATCH", returned.get("status").asText());
        assertTrue(returned.get("orgId").isNull());

        // 另一人在同一位置报了同大类的另一种类型（与 AI 不一致）→ 合并进事件并进复核队列 → 驳回 → 工单自动取消
        String other = token("handler-estate");
        long r2 = data(draft(other, lng, BASE_LAT + 0.00002)).get("id").asLong();
        assertEquals(eventId, data(submit(other, r2, Map.of("typeCode", "A02"))).at("/fusion/eventId").asLong());
        decide(reviewer, findTask(reviewer, r2), "REJECT");
        assertEquals("REJECTED", jdbc.sql("SELECT status FROM obstacle_event WHERE id = :id").param("id", eventId)
                .query(String.class).single());
        JsonNode cancelled = data(mvc.perform(get("/api/v1/admin/work-orders/" + orderId)
                .header("Authorization", operator)).andExpect(status().isOk()));
        assertEquals("CANCELLED", cancelled.at("/order/status").asText());
        JsonNode lastLog = cancelled.get("logs").get(cancelled.get("logs").size() - 1);
        assertEquals("CANCEL", lastLog.get("action").asText());
        assertTrue(lastLog.get("operatorName").isNull(), "系统自动取消");

        mvc.perform(get("/api/v1/admin/work-orders").header("Authorization", token("public1")))
                .andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------------ 工具

    private JsonNode findOrder(String token, long eventId) throws Exception {
        JsonNode records = data(mvc.perform(get("/api/v1/admin/work-orders").param("size", "100")
                .header("Authorization", token)).andExpect(status().isOk())).get("records");
        for (JsonNode r : records) {
            if (r.get("eventId").asLong() == eventId) {
                return r;
            }
        }
        fail("事件 " + eventId + " 没有工单");
        return null;
    }

    private long findTask(String token, long reportId) throws Exception {
        JsonNode records = data(mvc.perform(get("/api/v1/admin/review-tasks").param("size", "100")
                .header("Authorization", token)).andExpect(status().isOk())).get("records");
        for (JsonNode r : records) {
            if (r.get("reportId").asLong() == reportId) {
                return r.get("id").asLong();
            }
        }
        fail("上报 " + reportId + " 不在复核队列");
        return -1;
    }

    private void decide(String token, long taskId, String decision) throws Exception {
        mvc.perform(post("/api/v1/admin/review-tasks/" + taskId + "/decision").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"" + decision + "\"}"))
                .andExpect(status().isOk());
    }

    private ResultActions action(String token, long orderId, String action, Map<String, Object> body) throws Exception {
        var request = post("/api/v1/admin/work-orders/" + orderId + "/" + action).header("Authorization", token);
        if (body != null) {
            request = request.contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body));
        }
        return mvc.perform(request).andExpect(status().isOk());
    }

    private ResultActions rectify(String token, long orderId, String comment) throws Exception {
        return mvc.perform(multipart("/api/v1/admin/work-orders/" + orderId + "/rectification").file(photo())
                .param("comment", comment).header("Authorization", token)).andExpect(status().isOk());
    }

    private double alpha(String username) {
        return jdbc.sql("""
                        SELECT COALESCE((SELECT r.alpha FROM user_reputation r WHERE r.user_id = u.id), 3)
                        FROM sys_user u WHERE u.username = :name
                        """)
                .param("name", username).query(Double.class).single();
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
