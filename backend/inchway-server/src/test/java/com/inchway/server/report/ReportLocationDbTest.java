package com.inchway.server.report;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inchway.common.geo.CoordTransformer;
import com.inchway.common.geo.Crs;
import com.inchway.common.geo.LngLat;
import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.RequiresDatabase;
import com.inchway.server.support.RequiresObjectStorage;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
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
 * 位置校正（FR-U03）：提交时带上在地图上校正的位置，来源记为 MANUAL、精度记为 5 米，关联和融合都按校正后的位置算；
 * 离定位点超过 200 米、经纬度只给一个、坐标系不认识都拒绝。
 * 坐标是公开的示例点（北京东三环外），GCJ-02；每个测试往东错开 0.01°（约 850 米），也和其他测试的位置错开。
 */
@RequiresDatabase
@RequiresObjectStorage
class ReportLocationDbTest extends AbstractDbTest {

    private static final double BASE_LNG = 116.47;
    private static final double BASE_LAT = 39.96;
    /** 纬度 40° 附近，经度 1° 约 85 公里 */
    private static final double M_PER_DEG_LNG = 85_000;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private JdbcClient jdbc;

    @Test
    @DisplayName("校正后提交：位置换成校正点（来源 MANUAL、精度 5 米），新事件建在校正点上；不校正的仍是 GNSS")
    void correctionIsStoredAsManual() throws Exception {
        String alice = token("public1");
        double lng = BASE_LNG;
        long id = data(draft(alice, lng, BASE_LAT, 30)).get("id").asLong();
        assertEquals("GNSS", data(view(alice, id)).get("locSource").asText());

        double fixedLng = lng + 30 / M_PER_DEG_LNG;
        JsonNode s = data(submit(alice, id, Map.of("typeCode", "A01", "lng", fixedLng, "lat", BASE_LAT, "crs", "GCJ02"))
                .andExpect(status().isOk()));
        assertEquals("SUBMITTED", s.get("reportStatus").asText());
        long eventId = s.at("/fusion/eventId").asLong();

        JsonNode v = data(view(alice, id));
        assertEquals("MANUAL", v.get("locSource").asText());
        assertEquals(5.0, v.get("accuracyM").asDouble(), 1e-9);
        assertEquals(fixedLng, v.get("lng").asDouble(), 1e-6, "按 GCJ-02 取回来的就是校正点");
        assertEquals(BASE_LAT, v.get("lat").asDouble(), 1e-6);

        LngLat wgs = CoordTransformer.toWgs84(new LngLat(fixedLng, BASE_LAT), Crs.GCJ02);
        Map<String, Object> event = jdbc.sql("SELECT ST_X(geom) AS lng, ST_Y(geom) AS lat FROM obstacle_event WHERE id = :id")
                .param("id", eventId).query().singleRow();
        assertEquals(wgs.lng(), ((Number) event.get("lng")).doubleValue(), 1e-7, "数据库里存的是校正点的 WGS-84（铁律 1）");
        assertEquals(wgs.lat(), ((Number) event.get("lat")).doubleValue(), 1e-7);

        long plain = data(draft(alice, lng + 0.002, BASE_LAT, 10)).get("id").asLong();
        submit(alice, plain, Map.of("typeCode", "A01")).andExpect(status().isOk());
        JsonNode pv = data(view(alice, plain));
        assertEquals("GNSS", pv.get("locSource").asText());
        assertEquals(10.0, pv.get("accuracyM").asDouble(), 1e-9);
    }

    @Test
    @DisplayName("关联按校正后的位置：定位偏了 60 米的上报校正到事件旁边就合并；同样偏 60 米不校正的另建事件")
    void correctionDecidesAssociation() throws Exception {
        String alice = token("public1");
        String bob = token("public2");
        double lng = BASE_LNG + 0.01;
        long first = data(draft(alice, lng, BASE_LAT, 5)).get("id").asLong();
        long eventId = data(submit(alice, first, Map.of("typeCode", "A01")).andExpect(status().isOk()))
                .at("/fusion/eventId").asLong();

        // 定位偏东 60 米、精度 10 米：关联半径 max(15, 2 × 10) = 20 米，够不着事件；校正到事件以东 3 米（坐标系不填，默认 GCJ02）
        double off = lng + 60 / M_PER_DEG_LNG;
        long b = data(draft(bob, off, BASE_LAT, 10)).get("id").asLong();
        JsonNode sb = data(submit(bob, b, Map.of("typeCode", "A01", "lng", lng + 3 / M_PER_DEG_LNG, "lat", BASE_LAT))
                .andExpect(status().isOk()));
        assertEquals("MERGED", sb.get("reportStatus").asText());
        assertTrue(sb.at("/fusion/merged").asBoolean(), "校正后在 15 米关联半径内，合并");
        assertEquals(eventId, sb.at("/fusion/eventId").asLong());

        long c = data(draft(alice, off, BASE_LAT, 10)).get("id").asLong();
        JsonNode sc = data(submit(alice, c, Map.of("typeCode", "A01")).andExpect(status().isOk()));
        assertFalse(sc.at("/fusion/merged").asBoolean(), "不校正时按定位点关联，离事件 60 米，另建事件");
        assertNotEquals(eventId, sc.at("/fusion/eventId").asLong());
    }

    @Test
    @DisplayName("离定位点超过 200 米、经纬度只给一个、坐标系不认识、超出范围都拒绝；拒绝后上报原样，还能正常提交")
    void invalidCorrectionsAreRejected() throws Exception {
        String alice = token("public1");
        double lng = BASE_LNG + 0.02;
        long id = data(draft(alice, lng, BASE_LAT, 5)).get("id").asLong();

        submit(alice, id, Map.of("typeCode", "A01", "lng", lng + 300 / M_PER_DEG_LNG, "lat", BASE_LAT))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("超过 200 米")));
        submit(alice, id, Map.of("typeCode", "A01", "lng", lng))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("同时给经度和纬度")));
        submit(alice, id, Map.of("typeCode", "A01", "lng", lng, "lat", BASE_LAT, "crs", "BD09"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("不支持的坐标系")));
        submit(alice, id, Map.of("typeCode", "A01", "lng", 181, "lat", BASE_LAT))
                .andExpect(status().isBadRequest());

        JsonNode s = data(submit(alice, id, Map.of("typeCode", "A01")).andExpect(status().isOk()));
        assertEquals("SUBMITTED", s.get("reportStatus").asText());
        JsonNode v = data(view(alice, id));
        assertEquals("GNSS", v.get("locSource").asText(), "被拒的校正没有留下痕迹");
        assertEquals(lng, v.get("lng").asDouble(), 1e-6);
        assertEquals(5.0, v.get("accuracyM").asDouble(), 1e-9);
    }

    @Test
    @DisplayName("AI 识别失败的上报也能校正：进人工复核，位置已经换成校正点")
    void aiFailedReportKeepsCorrection() throws Exception {
        String alice = token("public1");
        double lng = BASE_LNG + 0.03;
        long id = data(draft(alice, lng, BASE_LAT, 20)).get("id").asLong();
        // 测试里 AI 用模拟模式（总是成功），建好草稿后改成识别失败的样子
        jdbc.sql("UPDATE obstacle_report SET status = 'AI_FAILED', ai_result = CAST(:r AS jsonb), ai_prob = NULL WHERE id = :id")
                .param("r", "{\"failed\":true,\"error\":\"AiUnavailableException\"}").param("id", id)
                .update();

        double fixedLng = lng - 40 / M_PER_DEG_LNG;
        JsonNode s = data(submit(alice, id, Map.of("typeCode", "A01", "lng", fixedLng, "lat", BASE_LAT, "crs", "GCJ02"))
                .andExpect(status().isOk()));
        assertEquals("IN_REVIEW", s.get("reportStatus").asText());

        JsonNode v = data(view(alice, id));
        assertEquals("MANUAL", v.get("locSource").asText());
        assertEquals(5.0, v.get("accuracyM").asDouble(), 1e-9);
        assertEquals(fixedLng, v.get("lng").asDouble(), 1e-6, "审核通过后按这个位置融合");

        // 复核工作台要看得出位置是上报者校正过的：这时的 5 米不是手机给的精度
        String reviewer = token("reviewer");
        JsonNode records = data(mvc.perform(get("/api/v1/admin/review-tasks").param("size", "100")
                .header("Authorization", reviewer)).andExpect(status().isOk())).get("records");
        long taskId = -1;
        for (JsonNode t : records) {
            if (t.get("reportId").asLong() == id) {
                taskId = t.get("id").asLong();
            }
        }
        assertTrue(taskId > 0, "复核队列里有这条上报的任务");
        JsonNode detail = data(mvc.perform(get("/api/v1/admin/review-tasks/" + taskId).param("crs", "GCJ02")
                .header("Authorization", reviewer)).andExpect(status().isOk()));
        assertEquals("MANUAL", detail.at("/report/locSource").asText());
        assertEquals(fixedLng, detail.at("/report/lng").asDouble(), 1e-6);

        // 审核通过：按校正点融合，新事件建在校正点上
        JsonNode decided = data(mvc.perform(post("/api/v1/admin/review-tasks/" + taskId + "/decision")
                        .header("Authorization", reviewer).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("decision", "APPROVE", "typeCode", "A01", "severity", 3))))
                .andExpect(status().isOk()));
        LngLat wgs = CoordTransformer.toWgs84(new LngLat(fixedLng, BASE_LAT), Crs.GCJ02);
        Map<String, Object> event = jdbc.sql("SELECT ST_X(geom) AS lng, ST_Y(geom) AS lat FROM obstacle_event WHERE id = :id")
                .param("id", decided.get("eventId").asLong()).query().singleRow();
        assertEquals(wgs.lng(), ((Number) event.get("lng")).doubleValue(), 1e-7, "事件建在校正点上，不是原来的定位点");
        assertEquals(wgs.lat(), ((Number) event.get("lat")).doubleValue(), 1e-7);
    }

    // ------------------------------------------------------------------ 工具

    private ResultActions draft(String token, double lng, double lat, double accuracy) throws Exception {
        return mvc.perform(multipart("/api/v1/reports/drafts").file(photo())
                        .param("lng", String.valueOf(lng)).param("lat", String.valueOf(lat)).param("crs", "GCJ02")
                        .param("accuracy", String.valueOf(accuracy))
                        .header("Authorization", token).header("Idempotency-Key", "k-" + UUID.randomUUID()))
                .andExpect(status().isOk());
    }

    private ResultActions submit(String token, long id, Map<String, Object> body) throws Exception {
        return mvc.perform(post("/api/v1/reports/" + id + "/submit").header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)));
    }

    private ResultActions view(String token, long id) throws Exception {
        return mvc.perform(get("/api/v1/reports/" + id).param("crs", "GCJ02").header("Authorization", token))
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
