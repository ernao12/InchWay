package com.inchway.server.help;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inchway.common.geo.Crs;
import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.RequiresDatabase;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * 求助全流程（FR-H04、FR-H05、FR-S07）：真实的 PostgreSQL 和 Redis（测试用 1 号库），推送用记录消息的假连接核对。
 * 每个测试用不同的求助者和不同的地点（上海附近的公开示例坐标，与试点无关），互不影响。
 */
@RequiresDatabase
class HelpFlowDbTest extends AbstractDbTest {

    private static final double DEG_PER_M_LAT = 1 / 111_000.0;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private HelpNotifier notifier;

    @Autowired
    private HelpService helpService;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private Clock clock;

    @Autowired
    private JdbcClient jdbc;

    @Test
    @DisplayName("1 公里内的志愿者收到推送 → 先到先得接单 → 共享位置、15 米内自动到达 → 结束服务后删除共享位置")
    void fullFlow() throws Exception {
        double lng = 121.47;
        double lat = 31.23;
        String requester = token("assisted1");
        String near = token("volunteer1");
        String far = token("volunteer2");
        grantHelp(requester);
        grantHelp(near);
        grantHelp(far);
        WebSocketSession requesterWs = socket("assisted1");
        WebSocketSession nearWs = socket("volunteer1");
        WebSocketSession farWs = socket("volunteer2");
        online(near, lng, lat + 300 * DEG_PER_M_LAT);
        online(far, lng, lat + 2000 * DEG_PER_M_LAT);

        String key = "help-" + UUID.randomUUID();
        JsonNode created = data(call(requester, post("/api/v1/help-requests").header("Idempotency-Key", key),
                body(lng, lat, "GUIDE_CROSSING")).andExpect(status().isOk()));
        long id = created.at("/help/id").asLong();
        assertEquals("BROADCASTING", created.at("/help/status").asText());
        assertEquals(1, created.get("notified").asInt(), "只推送给 1 公里内的志愿者");
        assertTrue(types(nearWs).contains("HELP_NEW"));
        assertFalse(types(farWs).contains("HELP_NEW"));
        JsonNode replay = data(call(requester, post("/api/v1/help-requests").header("Idempotency-Key", key),
                body(lng, lat, "GUIDE_CROSSING")));
        assertEquals(id, replay.at("/help/id").asLong(), "同一个 Idempotency-Key 返回同一个求助");
        call(requester, post("/api/v1/help-requests").header("Idempotency-Key", "help-" + UUID.randomUUID()),
                body(lng, lat, "OTHER")).andExpect(status().isConflict());

        call(far, post("/api/v1/help-requests/" + id + "/accept"), null).andExpect(status().isConflict());
        call(token("public1"), post("/api/v1/help-requests/" + id + "/accept"), null)
                .andExpect(status().isForbidden());
        JsonNode accepted = data(call(near, post("/api/v1/help-requests/" + id + "/accept").param("crs", "WGS84"),
                null).andExpect(status().isOk()));
        assertEquals("MATCHED", accepted.get("status").asText());
        assertEquals("VOLUNTEER", accepted.get("party").asText());
        call(near, post("/api/v1/help-requests/" + id + "/accept"), null).andExpect(status().isConflict());
        JsonNode acceptedMsg = last(requesterWs, "HELP_ACCEPTED");
        assertEquals("志愿者小周", acceptedMsg.at("/payload/volunteerName").asText());

        JsonNode mine = data(call(requester, get("/api/v1/help-requests/current").param("crs", "WGS84"), null));
        assertEquals(id, mine.get("id").asLong());
        assertEquals("REQUESTER", mine.get("party").asText());
        assertEquals(300, mine.get("distanceM").asDouble(), 5);
        // Redis GEO 按 52 位 geohash 存位置，精度约 0.6 米，取回的坐标会有这么大的偏差
        assertEquals(lng, mine.at("/counterpart/lng").asDouble(), 1e-5, "求助者看到志愿者的位置");

        JsonNode arrived = data(call(near, post("/api/v1/help-requests/" + id + "/location"),
                Map.of("lng", lng, "lat", lat + 10 * DEG_PER_M_LAT, "crs", "WGS84")));
        assertEquals("IN_SERVICE", arrived.get("status").asText(), "相距 15 米以内自动判定到达");
        assertTrue(types(requesterWs).contains("LOC_UPDATE"));
        assertTrue(types(requesterWs).contains("HELP_ARRIVED"));

        JsonNode finished = data(call(requester, post("/api/v1/help-requests/" + id + "/finish"), null)
                .andExpect(status().isOk()));
        assertEquals("FINISHED", finished.get("status").asText());
        assertEquals("REQUESTER", last(nearWs, "HELP_FINISHED").at("/payload/by").asText());
        assertFalse(Boolean.TRUE.equals(redis.hasKey(HelpRedis.LOC_PREFIX + id)), "结束后删除共享位置");
        assertTrue(data(call(requester, get("/api/v1/help-requests/current"), null)).isNull());
        assertTrue(data(call(near, get("/api/v1/help-requests/current"), null)).isNull());
    }

    @Test
    @DisplayName("1 公里内没人：60 秒后扩大到 3 公里重新推送，再过 60 秒仍无人接单就结束广播并提示求助者")
    void widenThenEscalate() throws Exception {
        double lng = 121.97;
        double lat = 31.23;
        String requester = token("public2");
        String v1 = token("volunteer1");
        String v2 = token("volunteer2");
        grantHelp(requester);
        grantHelp(v1);
        grantHelp(v2);
        WebSocketSession requesterWs = socket("public2");
        WebSocketSession farWs = socket("volunteer2");
        online(v2, lng, lat + 2000 * DEG_PER_M_LAT);
        online(v1, lng + 1, lat);

        JsonNode created = data(call(requester, post("/api/v1/help-requests")
                .header("Idempotency-Key", "help-" + UUID.randomUUID()), body(lng, lat, "FIND_ENTRANCE")));
        long id = created.at("/help/id").asLong();
        assertEquals(0, created.get("notified").asInt());

        Instant now = clock.instant();
        helpService.escalateDue(now.plus(Duration.ofSeconds(61)));
        JsonNode widened = last(farWs, "HELP_NEW");
        assertEquals(id, widened.at("/payload/helpId").asLong());
        assertEquals(3000, widened.at("/payload/radiusM").asInt(), "扩大到 3 公里后 2 公里外的志愿者收到推送");

        helpService.escalateDue(now.plus(Duration.ofSeconds(122)));
        assertTrue(last(requesterWs, "HELP_ESCALATED").at("/payload/message").asText().contains("紧急联系人"));
        assertTrue(types(farWs).contains("HELP_CANCELLED"));
        JsonNode detail = data(call(requester, get("/api/v1/help-requests/" + id), null));
        assertEquals("ESCALATED", detail.get("status").asText());
    }

    @Test
    @DisplayName("下线的志愿者收不到推送；上线后能在附近求助里看到；求助者取消后通知志愿者；只有志愿者能用志愿者接口")
    void presenceNearbyAndCancel() throws Exception {
        double lng = 122.47;
        double lat = 31.23;
        String requester = token("public1");
        String volunteer = token("volunteer1");
        grantHelp(requester);
        grantHelp(volunteer);
        WebSocketSession volunteerWs = socket("volunteer1");
        online(volunteer, lng, lat + 200 * DEG_PER_M_LAT);
        call(volunteer, post("/api/v1/volunteers/me/offline"), null).andExpect(status().isOk());
        assertFalse(data(call(volunteer, get("/api/v1/volunteers/me/presence"), null)).get("online").asBoolean());

        JsonNode created = data(call(requester, post("/api/v1/help-requests")
                .header("Idempotency-Key", "help-" + UUID.randomUUID()), body(lng, lat, "CARRY")));
        long id = created.at("/help/id").asLong();
        assertEquals(0, created.get("notified").asInt(), "下线的志愿者不推送");
        assertFalse(types(volunteerWs).contains("HELP_NEW"));

        online(volunteer, lng, lat + 200 * DEG_PER_M_LAT);
        JsonNode nearby = data(call(volunteer, get("/api/v1/help-requests/nearby")
                .param("lng", String.valueOf(lng)).param("lat", String.valueOf(lat + 200 * DEG_PER_M_LAT))
                .param("crs", "WGS84"), null));
        assertEquals(id, nearby.get(0).get("id").asLong());
        assertEquals(200, nearby.get(0).get("distanceM").asDouble(), 5);
        assertEquals("搬抬", nearby.get(0).get("needLabel").asText());

        JsonNode cancelled = data(call(requester, post("/api/v1/help-requests/" + id + "/cancel"), null));
        assertEquals("CANCELLED", cancelled.get("status").asText());
        assertEquals(id, last(volunteerWs, "HELP_CANCELLED").at("/payload/helpId").asLong());

        call(requester, post("/api/v1/volunteers/me/online"), Map.of("lng", lng, "lat", lat))
                .andExpect(status().isForbidden());
        call(token("public2"), get("/api/v1/help-requests/" + id), null).andExpect(status().isForbidden());

        // 心跳过期：GEO 里还有，但查询时会被当成下线并清掉
        redis.delete(HelpRedis.ALIVE_PREFIX + userId("volunteer1"));
        assertFalse(data(call(volunteer, get("/api/v1/volunteers/me/presence"), null)).get("online").asBoolean());
    }

    // ---- 辅助 ----

    private void grantHelp(String token) throws Exception {
        call(token, put("/api/v1/me/consents/HELP"), Map.of("policyVersion", "v1")).andExpect(status().isOk());
    }

    private void online(String token, double lng, double lat) throws Exception {
        call(token, post("/api/v1/volunteers/me/online"), Map.of("lng", lng, "lat", lat, "crs", "WGS84"))
                .andExpect(status().isOk());
    }

    private static Map<String, Object> body(double lng, double lat, String needType) {
        Map<String, Object> b = new HashMap<>();
        b.put("lng", lng);
        b.put("lat", lat);
        b.put("crs", "WGS84");
        b.put("needType", needType);
        return b;
    }

    /** 登记一个假的推送连接，之后能取出推给这个用户的消息。 */
    private WebSocketSession socket(String username) {
        WebSocketSession s = mock(WebSocketSession.class);
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(HelpNotifier.ATTR_USER, userId(username));
        attrs.put(HelpNotifier.ATTR_CRS, Crs.WGS84);
        when(s.getAttributes()).thenReturn(attrs);
        when(s.getId()).thenReturn("test-" + username + "-" + UUID.randomUUID());
        when(s.isOpen()).thenReturn(true);
        notifier.register(s);
        return s;
    }

    /** 推给这个假连接的全部消息（按顺序）。 */
    private List<JsonNode> messages(WebSocketSession s) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (var inv : mockingDetails(s).getInvocations()) {
            if (inv.getMethod().getName().equals("sendMessage")) {
                out.add(mapper.readTree(((TextMessage) inv.getArgument(0)).getPayload()));
            }
        }
        return out;
    }

    private List<String> types(WebSocketSession s) throws Exception {
        return messages(s).stream().map(m -> m.get("type").asText()).toList();
    }

    private JsonNode last(WebSocketSession s, String type) throws Exception {
        List<JsonNode> all = messages(s).stream().filter(m -> type.equals(m.get("type").asText())).toList();
        assertFalse(all.isEmpty(), "没有收到 " + type);
        return all.get(all.size() - 1);
    }

    private long userId(String username) {
        return jdbc.sql("SELECT id FROM sys_user WHERE username = :u").param("u", username).query(Long.class).single();
    }

    private ResultActions call(String token, MockHttpServletRequestBuilder request, Object body) throws Exception {
        request.header("Authorization", token);
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body));
        }
        return mvc.perform(request);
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
}
