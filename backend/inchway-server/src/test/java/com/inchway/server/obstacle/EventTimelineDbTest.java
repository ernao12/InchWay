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
import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.RequiresDatabase;
import com.inchway.server.support.RequiresObjectStorage;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** 事件可信度时间线（FR-W04）。坐标是公开的示例点（北京），与试点无关。 */
@RequiresDatabase
@RequiresObjectStorage
class EventTimelineDbTest extends AbstractDbTest {

    private static final double BASE_LNG = 116.70;
    private static final double BASE_LAT = 39.99;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Test
    @DisplayName("两条上报合并后生效：曲线从类型先验出发，在证据处跳变，末端等于当前可信度")
    void liveEventTimeline() throws Exception {
        String alice = token("public1");
        String bob = token("public2");
        String reviewer = token("reviewer");
        long r1 = data(draft(alice, BASE_LNG, BASE_LAT)).get("id").asLong();
        long eventId = data(submit(alice, r1, "A01")).at("/fusion/eventId").asLong();
        long r2 = data(draft(bob, BASE_LNG, BASE_LAT + 0.00003)).get("id").asLong();
        assertEquals(eventId, data(submit(bob, r2, "A01")).at("/fusion/eventId").asLong(), "合并进同一个事件");

        JsonNode t = data(mvc.perform(get("/api/v1/admin/events/" + eventId + "/timeline").param("crs", "GCJ02")
                .header("Authorization", reviewer)).andExpect(status().isOk()));
        JsonNode event = t.get("event");
        assertEquals("ACTIVE", event.get("status").asText());
        assertEquals(BASE_LNG, event.get("lng").asDouble(), 1e-6, "按请求的坐标系返回");
        assertEquals(0.75, t.at("/thresholds/on").asDouble(), 1e-9);
        assertEquals(0.60, t.at("/thresholds/keep").asDouble(), 1e-9);
        assertEquals(0.40, t.at("/thresholds/off").asDouble(), 1e-9);

        JsonNode evidence = t.get("evidence");
        assertEquals(2, evidence.size());
        for (JsonNode ev : evidence) {
            assertEquals("REPORT", ev.get("kind").asText());
            assertFalse(ev.get("userName").isNull(), "上报类证据带上报人");
            assertFalse(ev.get("reliability").isNull());
            assertEquals(0.8, ev.get("aiProb").asDouble(), 1e-9, "测试里是模拟 AI");
        }
        assertEquals("小李", evidence.get(0).get("userName").asText());
        assertTrue(evidence.get(1).get("credibilityAfter").asDouble() >= 0.75, "第二条上报后跨过生效阈值");

        JsonNode curve = t.get("curve");
        assertEquals(event.get("prior").asDouble(), curve.get(0).get("p").asDouble(), 1e-9, "第一条证据前是类型先验");
        OffsetDateTime previous = null;
        for (JsonNode point : curve) {
            OffsetDateTime at = OffsetDateTime.parse(point.get("t").asText());
            assertTrue(previous == null || !at.isBefore(previous), "曲线按时间排序");
            previous = at;
        }
        assertEquals(event.get("credibility").asDouble(), curve.get(curve.size() - 1).get("p").asDouble(), 1e-9,
                "活事件的曲线画到现在，末端就是当前可信度");
    }

    @Test
    @DisplayName("复核驳回的事件：最后一条证据是复核驳回（不带上报人），曲线停在驳回时刻")
    void rejectedEventTimeline() throws Exception {
        // 驳回会降低上报者信誉，用一个其他测试不依赖其信誉的账号上报
        String user = token("handler-estate");
        String reviewer = token("reviewer");
        long reportId = data(draft(user, BASE_LNG + 0.01, BASE_LAT)).get("id").asLong();
        long eventId = data(submit(user, reportId, "C01")).at("/fusion/eventId").asLong();
        long taskId = -1;
        for (JsonNode task : data(mvc.perform(get("/api/v1/admin/review-tasks").param("size", "100")
                .header("Authorization", reviewer)).andExpect(status().isOk())).get("records")) {
            if (task.get("reportId").asLong() == reportId) {
                taskId = task.get("id").asLong();
            }
        }
        assertTrue(taskId > 0, "改了 AI 的类型、可信度又拿不准，应该进了复核队列");
        mvc.perform(post("/api/v1/admin/review-tasks/" + taskId + "/decision").header("Authorization", reviewer)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"REJECT\"}"))
                .andExpect(status().isOk());

        JsonNode t = data(mvc.perform(get("/api/v1/admin/events/" + eventId + "/timeline")
                .header("Authorization", reviewer)).andExpect(status().isOk()));
        assertEquals("REJECTED", t.at("/event/status").asText());
        assertTrue(t.at("/event/nextTransitionAt").isNull(), "已结束的事件没有下一次检查时刻");
        JsonNode last = t.get("evidence").get(t.get("evidence").size() - 1);
        assertEquals("REVIEW_REJECT", last.get("kind").asText());
        assertTrue(last.get("userName").isNull() && last.get("reliability").isNull(), "复核类证据不带上报人");
        assertTrue(last.get("credibilityAfter").asDouble() <= 0.05 + 1e-9);
        JsonNode curve = t.get("curve");
        JsonNode end = curve.get(curve.size() - 1);
        assertEquals(last.get("createdAt").asText(), end.get("t").asText(), "已结束的事件画到结束那一刻");
        assertEquals(last.get("credibilityAfter").asDouble(), end.get("p").asDouble(), 1e-9);
    }

    @Test
    @DisplayName("只有管理端角色能看时间线；事件不存在返回 404")
    void permissions() throws Exception {
        mvc.perform(get("/api/v1/admin/events/1/timeline").header("Authorization", token("public1")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/admin/events/999999999/timeline").header("Authorization", token("operator")))
                .andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------ 工具

    private ResultActions draft(String token, double lng, double lat) throws Exception {
        return mvc.perform(multipart("/api/v1/reports/drafts").file(photo())
                .param("lng", String.valueOf(lng)).param("lat", String.valueOf(lat)).param("crs", "GCJ02")
                .param("accuracy", "5")
                .header("Authorization", token).header("Idempotency-Key", "k-" + UUID.randomUUID()));
    }

    private ResultActions submit(String token, long id, String typeCode) throws Exception {
        return mvc.perform(post("/api/v1/reports/" + id + "/submit").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of("typeCode", typeCode))))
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

    private static MockMultipartFile photo() throws IOException {
        BufferedImage img = new BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return new MockMultipartFile("photo", "photo.png", "image/png", out.toByteArray());
    }
}
