package com.inchway.server.privacy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inchway.server.help.HelpRedis;
import com.inchway.server.help.HelpService;
import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.RequiresDatabase;
import com.inchway.server.user.Role;
import com.inchway.server.user.UserService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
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

/**
 * 敏感个人信息单独同意与加密存储（SRS SEC-05、SEC-06）：
 * 每个用例用独立新建账号，避免与其他测试的演示账号状态相互干扰。
 */
@RequiresDatabase
class PrivacyConsentDbTest extends AbstractDbTest {

    private static final double LAT = 30.5;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private UserService users;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private HelpService helpService;

    @Autowired
    private PiiBackfill backfill;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private Clock clock;

    @Test
    @DisplayName("同意接口：默认两项未同意 → 同意 → 撤回 → 再次同意；审计表有记录；版本号不对返回 400")
    void consentLifecycleAndAudit() throws Exception {
        long uid = newUser("cons", Role.PUBLIC);
        String tk = token(username(uid));

        // 默认两项都未同意，顺序固定 HELP、PROFILE
        JsonNode list = data(call(tk, get("/api/v1/me/consents"), null).andExpect(status().isOk()));
        assertEquals(2, list.size());
        assertEquals("HELP", list.get(0).get("scope").asText());
        assertEquals("PROFILE", list.get(1).get("scope").asText());
        assertEquals("求助与位置共享", list.get(0).get("title").asText());
        assertEquals("残障状况与出行画像", list.get(1).get("title").asText());
        assertTrue(list.get(0).get("dataItems").size() >= 4);
        assertTrue(list.get(1).get("dataItems").size() >= 2);
        assertFalse(list.get(0).get("granted").asBoolean());
        assertFalse(list.get(1).get("granted").asBoolean());
        assertTrue(list.get(0).get("policyVersion").isNull());
        assertTrue(list.get(0).get("grantedAt").isNull());
        assertTrue(list.get(0).get("revokedAt").isNull());

        // 本来就没同意时撤回原样返回，不写审计
        JsonNode noop = data(call(tk, delete("/api/v1/me/consents/PROFILE"), null).andExpect(status().isOk()));
        assertFalse(noop.get("granted").asBoolean());
        assertTrue(noop.get("revokedAt").isNull());

        // 版本号不对返回 400 A0400
        JsonNode badVer = body(call(tk, put("/api/v1/me/consents/HELP"), Map.of("policyVersion", "v2"))
                .andExpect(status().isBadRequest()));
        assertEquals("A0400", badVer.get("code").asText());
        assertEquals("同意的文本已更新，请刷新后再看一遍", badVer.get("message").asText());

        // 同意 HELP（可重复调用）
        JsonNode granted = data(call(tk, put("/api/v1/me/consents/HELP"), Map.of("policyVersion", "v1"))
                .andExpect(status().isOk()));
        assertTrue(granted.get("granted").asBoolean());
        assertEquals("v1", granted.get("policyVersion").asText());
        assertFalse(granted.get("grantedAt").isNull());
        assertTrue(granted.get("revokedAt").isNull());
        call(tk, put("/api/v1/me/consents/HELP"), Map.of("policyVersion", "v1")).andExpect(status().isOk());

        // 撤回 HELP
        JsonNode revoked = data(call(tk, delete("/api/v1/me/consents/HELP"), null).andExpect(status().isOk()));
        assertFalse(revoked.get("granted").asBoolean());
        assertFalse(revoked.get("revokedAt").isNull());

        // 再次同意 HELP：revokedAt 置空
        JsonNode regranted = data(call(tk, put("/api/v1/me/consents/HELP"), Map.of("policyVersion", "v1"))
                .andExpect(status().isOk()));
        assertTrue(regranted.get("granted").asBoolean());
        assertTrue(regranted.get("revokedAt").isNull());

        // 审计日志有完整记录
        List<String> actions = jdbc.sql("""
                        SELECT action FROM audit_log
                        WHERE operator_id = :u AND target_type = 'USER' AND target_id = :u
                        ORDER BY id
                        """).param("u", uid).query(String.class).list();
        assertEquals(List.of("CONSENT_GRANT", "CONSENT_GRANT", "CONSENT_REVOKE", "CONSENT_GRANT"), actions);
    }

    @Test
    @DisplayName("检查点：未同意返回 403 A0313/A0314；STR 不受影响；参数错误的请求仍是 400")
    void checkpointsAndParamValidationOrder() throws Exception {
        long reqId = newUser("chkreq", Role.ASSISTED);
        long volId = newUser("chkvol", Role.VOLUNTEER);
        String reqTk = token(username(reqId));
        String volTk = token(username(volId));

        // 1) 未同意 HELP：发起求助、上线、附近求助、接单全部返回 403 A0313
        JsonNode rCreate = body(call(reqTk, post("/api/v1/help-requests").header("Idempotency-Key", "k-" + UUID.randomUUID()),
                Map.of("lng", 116.5, "lat", 39.9, "crs", "WGS84", "needType", "GUIDE_CROSSING"))
                .andExpect(status().isForbidden()));
        assertEquals("A0313", rCreate.get("code").asText());

        JsonNode rOnline = body(call(volTk, post("/api/v1/volunteers/me/online"),
                Map.of("lng", 116.5, "lat", 39.9, "crs", "WGS84")).andExpect(status().isForbidden()));
        assertEquals("A0313", rOnline.get("code").asText());

        JsonNode rNearby = body(call(volTk, get("/api/v1/help-requests/nearby")
                .param("lng", "116.5").param("lat", "39.9").param("crs", "WGS84"), null)
                .andExpect(status().isForbidden()));
        assertEquals("A0313", rNearby.get("code").asText());

        JsonNode rAccept = body(call(volTk, post("/api/v1/help-requests/999999/accept").param("crs", "WGS84"), null)
                .andExpect(status().isForbidden()));
        assertEquals("A0313", rAccept.get("code").asText());

        // 2) 未同意 HELP 但参数错：仍返回 400 A0400（先做参数校验，再查同意）
        assertEquals("A0400", body(call(reqTk, post("/api/v1/help-requests"),
                Map.of("lng", 116.5, "lat", 39.9, "crs", "WGS84", "needType", "GUIDE_CROSSING"))
                .andExpect(status().isBadRequest())).get("code").asText());
        assertEquals("A0400", body(call(reqTk, post("/api/v1/help-requests").header("Idempotency-Key", "k-" + UUID.randomUUID()),
                Map.of("lng", 116.5, "lat", 39.9, "crs", "WGS84"))
                .andExpect(status().isBadRequest())).get("code").asText());
        assertEquals("A0400", body(call(volTk, post("/api/v1/volunteers/me/online"),
                Map.of("lng", 200.0, "lat", 39.9, "crs", "WGS84"))
                .andExpect(status().isBadRequest())).get("code").asText());
        assertEquals("A0400", body(call(volTk, get("/api/v1/help-requests/nearby")
                .param("lng", "116.5").param("lat", "95.0").param("crs", "WGS84"), null)
                .andExpect(status().isBadRequest())).get("code").asText());

        // 3) 建一小段路网测试路线检查点（未同意 PROFILE）
        double x = 104.000;
        long a = node(x, LAT);
        long b = node(x + 0.001, LAT);
        edge(a, b, "SIDEWALK", 100);

        for (String sensitive : List.of("WC_M", "WC_E", "VI", "ELD")) {
            JsonNode blocked = body(call(reqTk, post("/api/v1/routes/plan"),
                    Map.of("from", Map.of("lng", x, "lat", LAT), "to", Map.of("lng", x + 0.001, "lat", LAT),
                            "profile", sensitive, "crs", "WGS84"))
                    .andExpect(status().isForbidden()));
            assertEquals("A0314", blocked.get("code").asText(), sensitive + " 需要 PROFILE 同意");
        }

        // STR、LUG 不是敏感画像，未同意也能正常规划
        for (String nonSensitive : List.of("STR", "LUG")) {
            JsonNode ok = data(call(reqTk, post("/api/v1/routes/plan"),
                    Map.of("from", Map.of("lng", x, "lat", LAT), "to", Map.of("lng", x + 0.001, "lat", LAT),
                            "profile", nonSensitive, "crs", "WGS84"))
                    .andExpect(status().isOk()));
            assertFalse(ok.get("route").isNull(), nonSensitive + " 不需要同意即可规划");
        }

        // 未同意 PROFILE 但参数错（to 和 stationName 同时传 / 非法 crs / 越界坐标）：仍返回 400
        assertEquals("A0400", body(call(reqTk, post("/api/v1/routes/plan"),
                Map.of("from", Map.of("lng", x, "lat", LAT), "to", Map.of("lng", x + 0.001, "lat", LAT),
                        "stationName", "花庄站", "profile", "VI", "crs", "WGS84"))
                .andExpect(status().isBadRequest())).get("code").asText());
        assertEquals("A0400", body(call(reqTk, post("/api/v1/routes/plan"),
                Map.of("from", Map.of("lng", 999, "lat", LAT), "to", Map.of("lng", x + 0.001, "lat", LAT),
                        "profile", "VI", "crs", "WGS84"))
                .andExpect(status().isBadRequest())).get("code").asText());
        assertEquals("A0400", body(call(reqTk, post("/api/v1/routes/plan"),
                Map.of("from", Map.of("lng", x, "lat", LAT), "to", Map.of("lng", x + 0.001, "lat", LAT),
                        "profile", "VI", "crs", "BAD"))
                .andExpect(status().isBadRequest())).get("code").asText());
    }

    @Test
    @DisplayName("加密存储、结束粗化与撤回处理：进行中撤回 409 A0507；结束后撤回抹去备注写 anonymized_at；在线志愿者撤回下线")
    void encryptionCoarseningAndRevocation() throws Exception {
        long reqId = newUser("encreq", Role.ASSISTED);
        long volId = newUser("encvol", Role.VOLUNTEER);
        String reqTk = token(username(reqId));
        String volTk = token(username(volId));
        grant(reqTk, "HELP");
        grant(volTk, "HELP");

        double rawLng = 118.123456;
        double rawLat = 32.654321;
        String secretNote = "盲杖折了，站在公交站台东侧十米处";

        // 志愿者上线
        call(volTk, post("/api/v1/volunteers/me/online"),
                Map.of("lng", rawLng, "lat", rawLat + 0.001, "crs", "WGS84")).andExpect(status().isOk());
        assertTrue(data(call(volTk, get("/api/v1/volunteers/me/presence"), null)).get("online").asBoolean());

        // 求助者发起带中文备注的求助
        JsonNode created = data(call(reqTk, post("/api/v1/help-requests")
                        .header("Idempotency-Key", "enc-" + UUID.randomUUID()),
                Map.of("lng", rawLng, "lat", rawLat, "crs", "WGS84", "needType", "GUIDE_CROSSING",
                        "note", secretNote))
                .andExpect(status().isOk()));
        long helpId = created.at("/help/id").asLong();
        assertEquals(secretNote, created.at("/help/note").asText(), "接口返回的备注与原文一致");

        // 核对数据库：note 为空，note_enc 为 v1: 开头且不含明文，coarsened_at 为空
        Map<String, Object> dbRow = jdbc.sql("""
                        SELECT note, note_enc, ST_X(geom) AS lng, ST_Y(geom) AS lat, coarsened_at, anonymized_at
                        FROM help_request WHERE id = :id
                        """).param("id", helpId).query().singleRow();
        assertNull(dbRow.get("note"), "新写入的明文列 note 必须为空");
        String enc = (String) dbRow.get("note_enc");
        assertNotNull(enc);
        assertTrue(enc.startsWith("v1:"), "密文应以 v1: 开头");
        assertFalse(enc.contains(secretNote));
        assertNull(dbRow.get("coarsened_at"), "进行中的求助不粗化");
        assertNull(dbRow.get("anonymized_at"));

        // 附近求助和详情接口返回的备注都已正确解密
        JsonNode nearby = data(call(volTk, get("/api/v1/help-requests/nearby")
                .param("lng", String.valueOf(rawLng)).param("lat", String.valueOf(rawLat + 0.001))
                .param("crs", "WGS84"), null).andExpect(status().isOk()));
        boolean foundNearby = false;
        for (JsonNode n : nearby) {
            if (n.get("id").asLong() == helpId) {
                assertEquals(secretNote, n.get("note").asText());
                foundNearby = true;
            }
        }
        assertTrue(foundNearby, "附近求助里应看到解密后的备注");

        // 求助广播中：求助者撤回 HELP 返回 409 A0507
        JsonNode inUseReq = body(call(reqTk, delete("/api/v1/me/consents/HELP"), null)
                .andExpect(status().isConflict()));
        assertEquals("A0507", inUseReq.get("code").asText());

        // 志愿者接单后：志愿者撤回 HELP 也返回 409 A0507
        call(volTk, post("/api/v1/help-requests/" + helpId + "/accept").param("crs", "WGS84"), null)
                .andExpect(status().isOk());
        JsonNode inUseVol = body(call(volTk, delete("/api/v1/me/consents/HELP"), null)
                .andExpect(status().isConflict()));
        assertEquals("A0507", inUseVol.get("code").asText());

        // 结束服务：位置粗化到 0.002 网格并写 coarsened_at
        call(reqTk, post("/api/v1/help-requests/" + helpId + "/finish").param("crs", "WGS84"), null)
                .andExpect(status().isOk());
        Map<String, Object> afterFinish = jdbc.sql("""
                        SELECT ST_X(geom) AS lng, ST_Y(geom) AS lat, coarsened_at, anonymized_at, note_enc
                        FROM help_request WHERE id = :id
                        """).param("id", helpId).query().singleRow();
        assertNotNull(afterFinish.get("coarsened_at"), "结束后应写入 coarsened_at");
        double cLng = ((Number) afterFinish.get("lng")).doubleValue();
        double cLat = ((Number) afterFinish.get("lat")).doubleValue();
        assertNotEquals(rawLng, cLng, 1e-6);
        assertEquals(Math.round(rawLng / 0.002) * 0.002, cLng, 1e-6, "经度应吸附到 0.002 度网格");
        assertEquals(Math.round(rawLat / 0.002) * 0.002, cLat, 1e-6, "纬度应吸附到 0.002 度网格");
        assertNotNull(afterFinish.get("note_enc"), "仅结束时保留加密备注，撤回时才抹去");

        // 结束后求助者撤回 HELP：抹去备注并写 anonymized_at
        call(reqTk, delete("/api/v1/me/consents/HELP"), null).andExpect(status().isOk());
        Map<String, Object> afterRevoke = jdbc.sql("""
                        SELECT note, note_enc, anonymized_at FROM help_request WHERE id = :id
                        """).param("id", helpId).query().singleRow();
        assertNull(afterRevoke.get("note"));
        assertNull(afterRevoke.get("note_enc"), "撤回同意后备注密文应抹去");
        assertNotNull(afterRevoke.get("anonymized_at"), "撤回同意后应写 anonymized_at");
        JsonNode detailAfter = data(call(reqTk, get("/api/v1/help-requests/" + helpId).param("crs", "WGS84"), null)
                .andExpect(status().isOk()));
        assertTrue(detailAfter.get("note").isNull());

        // 在线志愿者撤回 HELP：自动下线
        call(volTk, post("/api/v1/volunteers/me/online"),
                Map.of("lng", rawLng, "lat", rawLat, "crs", "WGS84")).andExpect(status().isOk());
        assertTrue(data(call(volTk, get("/api/v1/volunteers/me/presence"), null)).get("online").asBoolean());
        call(volTk, delete("/api/v1/me/consents/HELP"), null).andExpect(status().isOk());
        assertFalse(data(call(volTk, get("/api/v1/volunteers/me/presence"), null)).get("online").asBoolean(),
                "在线志愿者撤回同意后必须下线");
        assertFalse(Boolean.TRUE.equals(redis.hasKey("help:volunteer:alive:" + volId)));

        // 再验证 CANCELLED 和 ESCALATED 也会粗化并写 coarsened_at
        grant(reqTk, "HELP");
        long cancelId = data(call(reqTk, post("/api/v1/help-requests")
                        .header("Idempotency-Key", "can-" + UUID.randomUUID()),
                Map.of("lng", 118.234567, "lat", 32.345678, "crs", "WGS84", "needType", "OTHER"))
                .andExpect(status().isOk())).at("/help/id").asLong();
        call(reqTk, post("/api/v1/help-requests/" + cancelId + "/cancel").param("crs", "WGS84"), null)
                .andExpect(status().isOk());
        assertNotNull(jdbc.sql("SELECT coarsened_at FROM help_request WHERE id = :id")
                .param("id", cancelId).query(OffsetDateTime.class).single());

        long escId = data(call(reqTk, post("/api/v1/help-requests")
                        .header("Idempotency-Key", "esc-" + UUID.randomUUID()),
                Map.of("lng", 118.345678, "lat", 32.456789, "crs", "WGS84", "needType", "CARRY"))
                .andExpect(status().isOk())).at("/help/id").asLong();
        Instant now = clock.instant();
        helpService.escalateDue(now.plus(Duration.ofSeconds(61)));
        helpService.escalateDue(now.plus(Duration.ofSeconds(122)));
        assertNotNull(jdbc.sql("SELECT coarsened_at FROM help_request WHERE id = :id")
                .param("id", escId).query(OffsetDateTime.class).single());
    }

    @Test
    @DisplayName("PiiBackfill：把旧明文备注转为密文、粗化旧已结束求助位置；重复运行幂等不报错")
    void backfillLegacyRowsIsIdempotent() throws Exception {
        long uid = newUser("bfuser", Role.ASSISTED);
        String tk = token(username(uid));
        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        String legacyNote = "迁移前遗留的明文备注";
        double rawLng = 119.123456;
        double rawLat = 33.654321;

        long legacyId = jdbc.sql("""
                        INSERT INTO help_request (requester_id, status, need_type, note, note_enc, geom, radius_m,
                            idempotency_key, broadcast_at, created_at, finished_at)
                        VALUES (:u, 'FINISHED', 'OTHER', :note, NULL,
                            ST_SetSRID(ST_MakePoint(:lng, :lat), 4326), 1000, :k, :t, :t, :t)
                        RETURNING id
                        """)
                .param("u", uid).param("note", legacyNote).param("lng", rawLng).param("lat", rawLat)
                .param("k", "legacy-" + UUID.randomUUID()).param("t", now)
                .query(Long.class).single();

        // 回填前：note_enc 为空但 note 不为空的旧数据也能通过接口读出
        assertEquals(legacyNote, data(call(tk, get("/api/v1/help-requests/" + legacyId).param("crs", "WGS84"), null)
                .andExpect(status().isOk())).get("note").asText());

        // 执行回填
        PiiBackfill.BackfillResult first = backfill.backfill();
        assertTrue(first.encryptedNotes() >= 1);
        assertTrue(first.coarsenedLocations() >= 1);

        Map<String, Object> after = jdbc.sql("""
                        SELECT note, note_enc, ST_X(geom) AS lng, ST_Y(geom) AS lat, coarsened_at
                        FROM help_request WHERE id = :id
                        """).param("id", legacyId).query().singleRow();
        assertNull(after.get("note"), "回填后明文列应置空");
        String enc1 = (String) after.get("note_enc");
        assertNotNull(enc1);
        assertTrue(enc1.startsWith("v1:"));
        assertNotNull(after.get("coarsened_at"));
        assertEquals(Math.round(rawLng / 0.002) * 0.002, ((Number) after.get("lng")).doubleValue(), 1e-6);
        assertEquals(legacyNote, data(call(tk, get("/api/v1/help-requests/" + legacyId).param("crs", "WGS84"), null)
                .andExpect(status().isOk())).get("note").asText());

        // 重复运行幂等：不再修改已有密文与粗化记录
        PiiBackfill.BackfillResult second = backfill.backfill();
        assertEquals(0, second.encryptedNotes());
        assertEquals(0, second.coarsenedLocations());
        String enc2 = jdbc.sql("SELECT note_enc FROM help_request WHERE id = :id")
                .param("id", legacyId).query(String.class).single();
        assertEquals(enc1, enc2);
    }

    // ---- 辅助 ----

    private long newUser(String prefix, Role role) {
        String name = prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
        return users.create(name, DEMO_PASSWORD, "测试" + prefix, role, null).getId();
    }

    private String username(long id) {
        return users.get(id).getUsername();
    }

    private void grant(String token, String scope) throws Exception {
        call(token, put("/api/v1/me/consents/" + scope), Map.of("policyVersion", "v1")).andExpect(status().isOk());
    }

    private long node(double lng, double lat) {
        return jdbc.sql("INSERT INTO ped_node (node_type, geom) VALUES ('JUNCTION', ST_SetSRID(ST_MakePoint(:lng, :lat), 4326)) "
                        + "RETURNING id")
                .param("lng", lng).param("lat", lat).query(Long.class).single();
    }

    private long edge(long source, long target, String type, double length) {
        return jdbc.sql("""
                        INSERT INTO ped_edge (source, target, edge_type, length_m, slope_pct, geom)
                        SELECT :s, :t, :type, :len, 0, ST_MakeLine(a.geom, b.geom)
                        FROM ped_node a, ped_node b WHERE a.id = :s AND b.id = :t
                        RETURNING id
                        """)
                .param("s", source).param("t", target).param("type", type).param("len", length)
                .query(Long.class).single();
    }

    private ResultActions call(String token, MockHttpServletRequestBuilder request, Object payload) throws Exception {
        request.header("Authorization", token);
        if (payload != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(payload));
        }
        return mvc.perform(request);
    }

    private JsonNode body(ResultActions result) throws Exception {
        return mapper.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private JsonNode data(ResultActions result) throws Exception {
        return body(result).get("data");
    }

    private String token(String username) throws Exception {
        String resp = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("username", username, "password", DEMO_PASSWORD))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return "Bearer " + mapper.readTree(resp).at("/data/token").asText();
    }
}
