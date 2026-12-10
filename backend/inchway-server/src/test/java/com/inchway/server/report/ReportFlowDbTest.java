package com.inchway.server.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inchway.server.media.StorageProperties;
import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.RequiresDatabase;
import com.inchway.server.support.RequiresObjectStorage;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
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
 * 随手拍主链路端到端（M2 验收的后端部分）：建草稿 → AI 识别（测试里用模拟模式）→ 提交 → 融合 → 附近查询。
 * 每个测试用不同的位置，避免测试之间互相合并。坐标是公开的示例点（北京天安门附近），与试点无关。
 */
@RequiresDatabase
@RequiresObjectStorage
class ReportFlowDbTest extends AbstractDbTest {

    private static final double BASE_LNG = 116.404;
    private static final double BASE_LAT = 39.915;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private StorageProperties storage;

    @Autowired
    private ReportAiProcessor aiProcessor;

    @Test
    @DisplayName("两名新用户在 5 米内先后上报 A01：第一条新建事件（疑似），第二条合并后生效；附近查询能看到")
    void twoReportsMergeIntoActiveEvent() throws Exception {
        String alice = token("public1");
        String bob = token("public2");
        double lat = BASE_LAT;

        JsonNode d1 = data(draft(alice, BASE_LNG, lat, "k-" + UUID.randomUUID()).andExpect(status().isOk()));
        assertEquals("AI_DONE", d1.get("status").asText());
        assertEquals("mock", d1.at("/ai/provider").asText());
        assertEquals("GCJ02", d1.get("crs").asText());
        assertEquals(BASE_LNG, d1.get("lng").asDouble(), 1e-7, "返回坐标按请求的坐标系转回来");
        assertNotNull(d1.get("photoUrl").asText(null));

        JsonNode s1 = data(submit(alice, d1.get("id").asLong(), Map.of("typeCode", "A01", "severity", 3)));
        long eventId = s1.at("/fusion/eventId").asLong();
        assertEquals(false, s1.at("/fusion/merged").asBoolean());
        assertEquals("PENDING", s1.at("/fusion/eventStatus").asText());
        assertEquals(0.596, s1.at("/fusion/credibility").asDouble(), 0.005, "新用户 + AI 0.8");

        JsonNode d2 = data(draft(bob, BASE_LNG, lat + 0.00004, "k-" + UUID.randomUUID()).andExpect(status().isOk()));
        JsonNode s2 = data(submit(bob, d2.get("id").asLong(), Map.of("typeCode", "A01")));
        assertEquals(eventId, s2.at("/fusion/eventId").asLong());
        assertEquals(true, s2.at("/fusion/merged").asBoolean());
        assertEquals("ACTIVE", s2.at("/fusion/eventStatus").asText());
        assertEquals(0.836, s2.at("/fusion/credibility").asDouble(), 0.005);

        JsonNode nearby = data(mvc.perform(get("/api/v1/events/nearby")
                .param("lng", String.valueOf(BASE_LNG)).param("lat", String.valueOf(lat)).param("radius", "100")
                .header("Authorization", alice)).andExpect(status().isOk()));
        JsonNode event = null;
        for (JsonNode n : nearby) {
            if (n.get("id").asLong() == eventId) {
                event = n;
            }
        }
        assertNotNull(event, "附近查询应包含这个事件");
        assertEquals("ACTIVE", event.get("status").asText());
        assertEquals(2, event.get("reporterCount").asInt());
        assertEquals(0.836, event.get("credibility").asDouble(), 0.005, "数据库函数现算的可信度与引擎一致");
        assertEquals(BASE_LNG, event.get("lng").asDouble(), 1e-6);
        assertEquals(lat, event.get("lat").asDouble(), 1e-6);

        Long evidence = jdbc.sql("SELECT count(*) FROM obstacle_evidence WHERE event_id = :id").param("id", eventId)
                .query(Long.class).single();
        assertEquals(2, evidence);
    }

    @Test
    @DisplayName("同一个 Idempotency-Key 重试返回同一条草稿；不带 Key、不是图片、未登录都被拒")
    void idempotencyAndValidation() throws Exception {
        String alice = token("public1");
        String key = "k-" + UUID.randomUUID();
        long first = data(draft(alice, BASE_LNG + 0.01, BASE_LAT, key).andExpect(status().isOk())).get("id").asLong();
        long again = data(draft(alice, BASE_LNG + 0.01, BASE_LAT, key).andExpect(status().isOk())).get("id").asLong();
        assertEquals(first, again);

        String bob = token("public2");
        draft(bob, BASE_LNG + 0.01, BASE_LAT, key).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("A0506"));

        mvc.perform(multipart("/api/v1/reports/drafts").file(photo()).param("lng", "116.41").param("lat", "39.915")
                        .header("Authorization", alice))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("A0400"));
        mvc.perform(multipart("/api/v1/reports/drafts")
                        .file(new MockMultipartFile("photo", "x.png", "image/png", "not an image".getBytes()))
                        .param("lng", "116.41").param("lat", "39.915")
                        .header("Authorization", alice).header("Idempotency-Key", "k-" + UUID.randomUUID()))
                .andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/v1/reports/drafts").file(photo()).param("lng", "116.41").param("lat", "39.915")
                        .header("Idempotency-Key", "k-" + UUID.randomUUID()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("别人看不到、也不能提交我的上报；审核员能看，但照片只给打码图；不能重复提交；未知类型被拒")
    void ownershipAndSubmitRules() throws Exception {
        String alice = token("public1");
        long id = data(draft(alice, BASE_LNG + 0.02, BASE_LAT, "k-" + UUID.randomUUID())).get("id").asLong();

        mvc.perform(get("/api/v1/reports/" + id).header("Authorization", token("public2")))
                .andExpect(status().isNotFound());
        String reviewer = token("reviewer");

        // 照片：本人拿到原图；审核员只拿到打码图，原图要在复核工作台申请（记审计，FR-S02）
        String ownUrl = photoUrl(alice, id);
        assertTrue(ownUrl.contains("/" + storage.rawBucket() + "/"), ownUrl);
        assertNull(photoUrl(reviewer, id), "模拟 AI 不产出打码图，审核员这里拿不到任何照片");
        jdbc.sql("UPDATE report_media SET object_key_public = 'test/redacted-' || report_id || '.jpg' WHERE report_id = :id")
                .param("id", id).update();
        String reviewerUrl = photoUrl(reviewer, id);
        assertTrue(reviewerUrl.contains("/" + storage.publicBucket() + "/test/redacted-" + id + ".jpg"), reviewerUrl);
        assertTrue(photoUrl(alice, id).contains("/" + storage.rawBucket() + "/"), "本人仍看原图");
        mvc.perform(post("/api/v1/reports/" + id + "/submit").header("Authorization", token("public2"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"typeCode\":\"A01\"}"))
                .andExpect(status().isNotFound());

        mvc.perform(post("/api/v1/reports/" + id + "/submit").header("Authorization", alice)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"typeCode\":\"Z99\"}"))
                .andExpect(status().isBadRequest());
        submit(alice, id, Map.of("typeCode", "A02"));
        mvc.perform(post("/api/v1/reports/" + id + "/submit").header("Authorization", alice)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"typeCode\":\"A02\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("A0506"))
                .andExpect(jsonPath("$.message").value("这条上报已经提交过了"));

        JsonNode mine = data(mvc.perform(get("/api/v1/reports/mine").header("Authorization", alice)));
        assertTrue(mine.get("total").asLong() >= 1);
        for (JsonNode r : mine.get("records")) {
            assertTrue(r.get("id").asLong() > 0);
        }
    }

    @Test
    @DisplayName("后端重启时正在识别的草稿：启动后接着识别，不会一直停在“识别中”（概要设计 OI-D2）")
    void resumeAiPendingAfterRestart() throws Exception {
        String alice = token("public1");
        long id = data(draft(alice, BASE_LNG + 0.03, BASE_LAT, "k-" + UUID.randomUUID())).get("id").asLong();
        // 模拟识别途中停机：结果没写回，草稿停在 AI_PENDING，这时不能提交
        jdbc.sql("UPDATE obstacle_report SET status = 'AI_PENDING', ai_result = NULL, ai_done_at = NULL WHERE id = :id")
                .param("id", id).update();
        mvc.perform(post("/api/v1/reports/" + id + "/submit").header("Authorization", alice)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"typeCode\":\"A01\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("AI 还在识别，请稍后再提交"));

        assertTrue(aiProcessor.resumePending() >= 1);
        JsonNode d = data(mvc.perform(get("/api/v1/reports/" + id).header("Authorization", alice))
                .andExpect(status().isOk()));
        assertEquals("AI_DONE", d.get("status").asText());
        assertNotNull(d.get("ai").get("typeCode").asText(null), d.toString());
    }

    @Test
    @DisplayName("施工围挡填了预计结束日期：事件记下期限，下一次检查点就是到期时刻")
    void constructionWithExpectedEnd() throws Exception {
        String alice = token("public1");
        long id = data(draft(alice, BASE_LNG + 0.03, BASE_LAT, "k-" + UUID.randomUUID())).get("id").asLong();
        LocalDate end = LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(3);
        JsonNode s = data(submit(alice, id, Map.of("typeCode", "C02", "expectedEndDate", end.toString())));
        long eventId = s.at("/fusion/eventId").asLong();

        Map<String, Object> row = jdbc.sql("SELECT expected_end_at, next_transition_at FROM obstacle_event WHERE id = :id")
                .param("id", eventId).query().singleRow();
        OffsetDateTime expected = end.plusDays(1).atStartOfDay(ZoneId.of("Asia/Shanghai")).toOffsetDateTime();
        assertEquals(expected.toInstant(), ((OffsetDateTime) toOdt(row.get("expected_end_at"))).toInstant());
        assertEquals(expected.toInstant(), ((OffsetDateTime) toOdt(row.get("next_transition_at"))).toInstant());
    }

    @Test
    @DisplayName("预计结束日期只能选今天到 90 天以内：昨天、第 91 天被拒，今天和第 90 天可以（系统测试缺陷 D-01）")
    void expectedEndDateRange() throws Exception {
        String alice = token("public1");
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        double lng = BASE_LNG + 0.05;
        for (int days : new int[] {-1, 91}) {
            long id = data(draft(alice, lng, BASE_LAT, "k-" + UUID.randomUUID())).get("id").asLong();
            mvc.perform(post("/api/v1/reports/" + id + "/submit").header("Authorization", alice)
                            .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(
                                    Map.of("typeCode", "C02", "expectedEndDate", today.plusDays(days).toString()))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("A0400"))
                    .andExpect(jsonPath("$.message").value("预计结束日期只能选今天到 90 天以内"));
            JsonNode stillDraft = data(mvc.perform(get("/api/v1/reports/" + id).header("Authorization", alice)));
            assertEquals("AI_DONE", stillDraft.get("status").asText(), "被拒后草稿还能改了再提交");
        }
        for (int days : new int[] {0, 90}) {
            long id = data(draft(alice, lng, BASE_LAT, "k-" + UUID.randomUUID())).get("id").asLong();
            submit(alice, id, Map.of("typeCode", "C02", "expectedEndDate", today.plusDays(days).toString()));
        }
    }

    @Test
    @DisplayName("管理端按地图可视范围查事件、取外包框：管理员能看到，公众被拒，范围太大报参数错误")
    void adminMapByViewport() throws Exception {
        String alice = token("public1");
        double lng = BASE_LNG + 0.04;
        long id = data(draft(alice, lng, BASE_LAT, "k-" + UUID.randomUUID())).get("id").asLong();
        long eventId = data(submit(alice, id, Map.of("typeCode", "C01"))).at("/fusion/eventId").asLong();

        String bbox = (lng - 0.005) + "," + (BASE_LAT - 0.005) + "," + (lng + 0.005) + "," + (BASE_LAT + 0.005);
        JsonNode events = data(mvc.perform(get("/api/v1/admin/events").param("bbox", bbox)
                .header("Authorization", token("reviewer"))).andExpect(status().isOk()));
        boolean found = false;
        for (JsonNode e : events) {
            if (e.get("id").asLong() == eventId) {
                found = true;
                assertEquals(lng, e.get("lng").asDouble(), 1e-6, "按 GCJ02 返回，与上报时的坐标一致");
            }
        }
        assertTrue(found, "可视范围内应有这个事件");

        JsonNode ext = data(mvc.perform(get("/api/v1/admin/events/extent")
                .header("Authorization", token("reviewer"))).andExpect(status().isOk()));
        assertTrue(ext.get("count").asLong() >= 1);
        assertTrue(ext.get("minLng").asDouble() <= lng + 1e-6 && ext.get("maxLng").asDouble() >= lng - 1e-6,
                "外包框包含这个事件（经度）");
        assertTrue(ext.get("minLat").asDouble() <= BASE_LAT + 1e-6 && ext.get("maxLat").asDouble() >= BASE_LAT - 1e-6,
                "外包框包含这个事件（纬度）");

        mvc.perform(get("/api/v1/admin/events").param("bbox", bbox).header("Authorization", alice))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/admin/events/extent").header("Authorization", alice))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/admin/events").param("bbox", "100,20,110,30").header("Authorization", token("reviewer")))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("附近查询的半径要大于 0、不超过 2000 米，提示写清 0 不行（系统测试缺陷 D-05）")
    void nearbyRadiusRange() throws Exception {
        String alice = token("public1");
        for (String radius : new String[] {"0", "-1", "2000.5", "NaN"}) {
            mvc.perform(get("/api/v1/events/nearby").header("Authorization", alice)
                            .param("lng", String.valueOf(BASE_LNG)).param("lat", String.valueOf(BASE_LAT))
                            .param("radius", radius))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("A0400"))
                    .andExpect(jsonPath("$.message").value("radius 要大于 0 米、不超过 2000 米"));
        }
        mvc.perform(get("/api/v1/events/nearby").header("Authorization", alice)
                        .param("lng", String.valueOf(BASE_LNG)).param("lat", String.valueOf(BASE_LAT))
                        .param("radius", "2000"))
                .andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ 工具

    private ResultActions draft(String token, double lng, double lat, String key) throws Exception {
        return mvc.perform(multipart("/api/v1/reports/drafts").file(photo())
                .param("lng", String.valueOf(lng)).param("lat", String.valueOf(lat)).param("crs", "GCJ02")
                .param("accuracy", "5")
                .header("Authorization", token).header("Idempotency-Key", key));
    }

    private ResultActions submit(String token, long id, Map<String, Object> body) throws Exception {
        return mvc.perform(post("/api/v1/reports/" + id + "/submit").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)))
                .andExpect(status().isOk());
    }

    private JsonNode data(ResultActions result) throws Exception {
        return mapper.readTree(result.andReturn().getResponse().getContentAsString()).get("data");
    }

    /** 查看者拿到的照片链接；没有时为 null。 */
    private String photoUrl(String token, long reportId) throws Exception {
        return data(mvc.perform(get("/api/v1/reports/" + reportId).header("Authorization", token))
                .andExpect(status().isOk())).get("photoUrl").asText(null);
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

    /** JDBC 驱动对 timestamptz 可能返回 OffsetDateTime 或 java.sql.Timestamp，统一成 OffsetDateTime。 */
    private static Object toOdt(Object v) {
        if (v instanceof java.sql.Timestamp ts) {
            return ts.toInstant().atOffset(java.time.ZoneOffset.UTC);
        }
        return v;
    }
}
