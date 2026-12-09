package com.inchway.server.obstacle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inchway.fusion.FusionParams;
import com.inchway.fusion.LogOdds;
import com.inchway.fusion.Reputation;
import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.RequiresDatabase;
import com.inchway.server.support.RequiresObjectStorage;
import com.inchway.server.support.StoredReputation;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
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
 * “还在吗？”反馈（FR-U06）和“否认了后来被证实的事件 β + 1”（FR-S05）。
 *
 * <p>反馈本身不改信誉，用哪个账号都行；复核通过会给上报人记“被证实”、给被证实的否认人 β + 1，这两类只用其他测试
 * 不依赖其信誉的账号（handler-estate 上报，handler-city、operator 否认）。期望的 Δℓ 按账号当时的信誉现算，
 * 不受测试执行顺序影响；服务端用信誉前先按遗忘收缩到当时（规划 §6.2.5），期望值也一样收缩。
 * 坐标是公开的示例点（北京），与试点无关。
 */
@RequiresDatabase
@RequiresObjectStorage
class EventFeedbackDbTest extends AbstractDbTest {

    private static final double BASE_LNG = 116.60;
    private static final double BASE_LAT = 40.05;
    private static final double DEG_PER_M_LAT = 1 / 111_000.0;
    /** 按此刻的信誉现算 Δℓ 时的容差：服务端取信誉比测试早几十毫秒，这段时间的遗忘让 Δℓ 差 1e-9 量级。 */
    private static final double NOW_EPS = 1e-7;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private FusionParams params;

    @Autowired
    private Clock clock;

    @Test
    @DisplayName("确认让可信度上升、否认让它下降；Δℓ 符合信誉公式，并与事件时间线里的一致")
    void confirmAndDenyMoveCredibility() throws Exception {
        double lng = BASE_LNG;
        double lat = BASE_LAT;
        long eventId = newEvent(token("operator"), lng, lat, "A01", 3);

        JsonNode c = data(feedback(token("public1"), eventId, true, lng, lat + 30 * DEG_PER_M_LAT)
                .andExpect(status().isOk()));
        assertEquals(params.wConfirm() * Math.max(0, LogOdds.logit(reliability("public1"))),
                c.get("deltaLogOdds").asDouble(), NOW_EPS);
        assertEquals(1.0, c.get("weight").asDouble(), 1e-12, "第一次反馈不打折");
        assertTrue(c.get("credibility").asDouble() > c.get("credibilityBefore").asDouble(), "确认后上升");
        assertEquals(30, c.get("distanceM").asDouble(), 1.0, "反馈人站在 30 米外");
        assertTrue(c.get("stillThere").asBoolean());

        JsonNode d = data(feedback(token("public2"), eventId, false, lng, lat).andExpect(status().isOk()));
        assertEquals(-params.wDeny() * Math.max(0, LogOdds.logit(reliability("public2"))),
                d.get("deltaLogOdds").asDouble(), NOW_EPS);
        assertTrue(d.get("credibility").asDouble() < d.get("credibilityBefore").asDouble(), "否认后下降");
        assertEquals("PENDING", d.get("status").asText());

        JsonNode evidence = data(mvc.perform(get("/api/v1/admin/events/" + eventId + "/timeline")
                .header("Authorization", token("operator"))).andExpect(status().isOk())).get("evidence");
        JsonNode confirm = evidence.get(evidence.size() - 2);
        JsonNode deny = evidence.get(evidence.size() - 1);
        assertEquals("CONFIRM", confirm.get("kind").asText());
        assertEquals("DENY", deny.get("kind").asText());
        assertEquals(c.get("deltaLogOdds").asDouble(), confirm.get("deltaLogOdds").asDouble(), 1e-12);
        assertEquals(c.get("credibility").asDouble(), confirm.get("credibilityAfter").asDouble(), 1e-12);
        assertEquals(d.get("deltaLogOdds").asDouble(), deny.get("deltaLogOdds").asDouble(), 1e-12);
        assertEquals("小李", confirm.get("userName").asText(), "反馈类证据带反馈人");
        assertTrue(confirm.get("reportId").isNull(), "反馈不对应上报");
    }

    @Test
    @DisplayName("离事件超过 200 米不能反馈；同一用户 10 分钟内不能重复；过了冷却期的重复反馈按 γ 折扣；详情带我的反馈")
    void distanceCooldownDiscountAndDetail() throws Exception {
        double lng = BASE_LNG + 0.003;
        double lat = BASE_LAT;
        long eventId = newEvent(token("operator"), lng, lat, "A01", 3);
        String user = token("volunteer1");

        String far = feedback(user, eventId, true, lng + 0.01, lat).andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();
        assertTrue(message(far).contains("200 米以内"), message(far));

        JsonNode first = data(feedback(user, eventId, true, lng, lat).andExpect(status().isOk()));
        assertEquals(1.0, first.get("weight").asDouble(), 1e-12);
        String again = feedback(user, eventId, false, lng, lat).andExpect(status().isConflict())
                .andReturn().getResponse().getContentAsString();
        assertTrue(message(again).contains("10 分钟"), message(again));

        // 把第一次反馈挪到 11 分钟前：过了冷却期，但还在 24 小时的多样性窗口里
        shiftFeedback(eventId, "volunteer1", Duration.ofMinutes(11));
        JsonNode second = data(feedback(user, eventId, true, lng, lat).andExpect(status().isOk()));
        assertEquals(params.gamma(), second.get("weight").asDouble(), 1e-12, "同一用户第 2 条证据乘 γ");
        assertEquals(params.gamma() * first.get("deltaLogOdds").asDouble(), second.get("deltaLogOdds").asDouble(), 1e-9);

        JsonNode detail = data(mvc.perform(get("/api/v1/events/" + eventId).param("crs", "GCJ02")
                .header("Authorization", user)).andExpect(status().isOk()));
        assertEquals("PENDING", detail.get("status").asText());
        assertEquals(lng, detail.get("lng").asDouble(), 1e-6, "按请求的坐标系返回");
        assertEquals("GCJ02", detail.get("crs").asText());
        assertEquals(2, detail.get("confirmCount").asInt());
        assertEquals(0, detail.get("denyCount").asInt());
        assertEquals(1, detail.get("reporterCount").asInt());
        assertTrue(detail.at("/myFeedback/stillThere").asBoolean());
        assertFalse(detail.get("nextFeedbackAt").isNull(), "刚反馈过，要等冷却期");
        assertEquals(200, detail.get("feedbackRadiusM").asDouble(), 1e-9);
        assertEquals(second.get("credibility").asDouble(), detail.get("credibility").asDouble(), 1e-4,
                "数据库函数现算的可信度与融合结果一致");

        JsonNode other = data(mvc.perform(get("/api/v1/events/" + eventId).header("Authorization", token("public2")))
                .andExpect(status().isOk()));
        assertTrue(other.get("myFeedback").isNull(), "别人没反馈过");
        assertTrue(other.get("nextFeedbackAt").isNull());
    }

    @Test
    @DisplayName("已结束的事件不能反馈（409），详情照常返回；事件不存在返回 404；缺少字段返回 400")
    void endedMissingAndInvalid() throws Exception {
        double lng = BASE_LNG + 0.006;
        long eventId = newEvent(token("operator"), lng, BASE_LAT, "A01", 3);
        jdbc.sql("UPDATE obstacle_event SET status = 'EXPIRED' WHERE id = :id").param("id", eventId).update();
        String user = token("public1");

        String ended = feedback(user, eventId, true, lng, BASE_LAT).andExpect(status().isConflict())
                .andReturn().getResponse().getContentAsString();
        assertTrue(message(ended).contains("失效"), message(ended));
        JsonNode detail = data(mvc.perform(get("/api/v1/events/" + eventId).header("Authorization", user))
                .andExpect(status().isOk()));
        assertEquals("EXPIRED", detail.get("status").asText());
        assertTrue(detail.get("nextFeedbackAt").isNull());

        feedback(user, 999_999_999L, true, lng, BASE_LAT).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/events/999999999").header("Authorization", user)).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/events/" + eventId + "/feedback").header("Authorization", user)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"lng\":116.6,\"lat\":40.05}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/events/" + eventId + "/feedback")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"stillThere\":true,\"lng\":116.6,\"lat\":40.05}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("永久类型：复核通过后，之前说“没了”的用户 β + 1；同一人否认两次也只加一次")
    void refutedDenialOnPermanentType() throws Exception {
        double lng = BASE_LNG + 0.009;
        double lat = BASE_LAT;
        String reporter = token("handler-estate");
        long reportId = draftId(reporter, lng, lat);
        long eventId = submitForEvent(reporter, reportId, "A03", 4);
        // 先有人确认，免得两次否认把事件压到失效阈值以下（那样复核就不会再改事件）
        feedback(token("public2"), eventId, true, lng, lat).andExpect(status().isOk());
        StoredReputation before = StoredReputation.of(jdbc, "handler-city");
        String denier = token("handler-city");
        feedback(denier, eventId, false, lng, lat).andExpect(status().isOk());
        shiftFeedback(eventId, "handler-city", Duration.ofMinutes(11));
        feedback(denier, eventId, false, lng, lat).andExpect(status().isOk());

        JsonNode result = approve(reportId);
        assertEquals("ACTIVE", result.get("eventStatus").asText(), "复核改的是活事件");
        // 写入时先按遗忘收缩到这次复核的时刻，再 β + 1
        StoredReputation after = StoredReputation.of(jdbc, "handler-city");
        Reputation expected = before.at(after.updatedAt()).denialRefuted();
        assertEquals(expected.beta(), after.value().beta(), 1e-9, "否认被证实：β + 1，两次否认只算一次");
        assertEquals(expected.alpha(), after.value().alpha(), 1e-9, "α 不加，只随遗忘收缩");
    }

    @Test
    @DisplayName("会衰减的类型：拍照之后才说“没了”的不算被证实（障碍可能真的没了），信誉不变")
    void denialAfterPhotoIsNotRefuted() throws Exception {
        double lng = BASE_LNG + 0.012;
        double lat = BASE_LAT;
        String reporter = token("handler-estate");
        long reportId = draftId(reporter, lng, lat);
        long eventId = submitForEvent(reporter, reportId, "A01", 4);
        feedback(token("public2"), eventId, true, lng, lat).andExpect(status().isOk());
        StoredReputation before = StoredReputation.of(jdbc, "operator");
        feedback(token("operator"), eventId, false, lng, lat).andExpect(status().isOk());

        JsonNode result = approve(reportId);
        assertEquals("ACTIVE", result.get("eventStatus").asText(), "复核改的是活事件");
        assertEquals(before, StoredReputation.of(jdbc, "operator"), "没有被证实的否认，信誉记录不变");
    }

    // ------------------------------------------------------------------ 工具

    private long newEvent(String token, double lng, double lat, String typeCode, int severity) throws Exception {
        return submitForEvent(token, draftId(token, lng, lat), typeCode, severity);
    }

    private long draftId(String token, double lng, double lat) throws Exception {
        return data(mvc.perform(multipart("/api/v1/reports/drafts").file(photo())
                .param("lng", String.valueOf(lng)).param("lat", String.valueOf(lat)).param("crs", "GCJ02")
                .param("accuracy", "5")
                .header("Authorization", token).header("Idempotency-Key", "k-" + UUID.randomUUID()))
                .andExpect(status().isOk())).get("id").asLong();
    }

    private long submitForEvent(String token, long reportId, String typeCode, int severity) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("typeCode", typeCode);
        body.put("severity", severity);
        return data(mvc.perform(post("/api/v1/reports/" + reportId + "/submit").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)))
                .andExpect(status().isOk())).at("/fusion/eventId").asLong();
    }

    private ResultActions feedback(String token, long eventId, boolean stillThere, double lng, double lat)
            throws Exception {
        Map<String, Object> body = Map.of("stillThere", stillThere, "lng", lng, "lat", lat, "crs", "GCJ02");
        return mvc.perform(post("/api/v1/events/" + eventId + "/feedback").header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)));
    }

    /** 审核员通过这条上报的复核任务，返回复核结果。 */
    private JsonNode approve(long reportId) throws Exception {
        String reviewer = token("reviewer");
        long taskId = -1;
        for (JsonNode task : data(mvc.perform(get("/api/v1/admin/review-tasks").param("size", "100")
                .header("Authorization", reviewer)).andExpect(status().isOk())).get("records")) {
            if (task.get("reportId").asLong() == reportId) {
                taskId = task.get("id").asLong();
            }
        }
        assertTrue(taskId > 0, "严重度 4 的上报应该进了复核队列");
        return data(mvc.perform(post("/api/v1/admin/review-tasks/" + taskId + "/decision")
                        .header("Authorization", reviewer)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"APPROVE\"}"))
                .andExpect(status().isOk()));
    }

    /** 把某人对这个事件的反馈往前挪，模拟时间过去（测试用系统时钟，不能快进）。 */
    private void shiftFeedback(long eventId, String username, Duration back) {
        jdbc.sql("""
                        UPDATE obstacle_evidence SET created_at = created_at - make_interval(secs => :secs)
                        WHERE event_id = :id AND kind IN ('CONFIRM', 'DENY')
                          AND user_id = (SELECT id FROM sys_user WHERE username = :username)
                        """)
                .param("secs", (double) back.toSeconds()).param("id", eventId).param("username", username)
                .update();
    }

    /** 服务端此刻会用的信誉：存的值按遗忘收缩到现在。 */
    private double reliability(String username) {
        return StoredReputation.of(jdbc, username).at(clock.instant()).reliability();
    }

    private JsonNode data(ResultActions result) throws Exception {
        return mapper.readTree(result.andReturn().getResponse().getContentAsString()).get("data");
    }

    private String message(String body) throws IOException {
        return mapper.readTree(body).get("message").asText();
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
