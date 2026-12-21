package com.inchway.server.volunteer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.RequiresDatabase;
import com.inchway.server.user.Role;
import com.inchway.server.user.UserService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 志愿者申请与审核（FR-W10）。申请人用测试里新建的公众账号，不动其他测试依赖的演示账号。
 */
@RequiresDatabase
class VolunteerFlowDbTest extends AbstractDbTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private UserService users;

    @Autowired
    private JdbcClient jdbc;

    @Test
    @DisplayName("申请 → 审核中修改 → 驳回（必须写原因）→ 重新申请 → 通过后马上能上线 → 停用后不能上线 → 恢复；都记审计日志")
    void applyReviewSuspend() throws Exception {
        long id = newPublicUser("vcand");
        String me = token(username(id));
        String operator = token("operator");

        assertTrue(data(call(me, get("/api/v1/volunteers/me/application"), null)).isNull());
        JsonNode applied = data(call(me, post("/api/v1/volunteers/me/application"),
                Map.of("skills", List.of("GUIDE_CROSSING"), "intro", "周末有空")).andExpect(status().isOk()));
        assertEquals("PENDING", applied.get("status").asText());
        JsonNode edited = data(call(me, post("/api/v1/volunteers/me/application"),
                Map.of("skills", List.of("GUIDE_CROSSING", "CARRY"), "intro", "周末和晚上有空")));
        assertEquals(List.of("引导过街", "搬抬"), mapper.convertValue(edited.get("skillLabels"), List.class));

        call(token("reviewer"), get("/api/v1/admin/volunteers"), null).andExpect(status().isForbidden());
        JsonNode pending = data(call(operator, get("/api/v1/admin/volunteers").param("status", "PENDING"), null));
        assertTrue(pending.get("records").findValuesAsText("userId").contains(String.valueOf(id)));

        call(operator, post("/api/v1/admin/volunteers/" + id + "/reject"), Map.of())
                .andExpect(status().isBadRequest());
        call(operator, post("/api/v1/admin/volunteers/" + id + "/reject"), Map.of("comment", "请补充可服务的时间段"))
                .andExpect(status().isOk());
        JsonNode rejected = data(call(me, get("/api/v1/volunteers/me/application"), null));
        assertEquals("REJECTED", rejected.get("status").asText());
        assertEquals("请补充可服务的时间段", rejected.get("reviewComment").asText());

        call(me, post("/api/v1/volunteers/me/application"),
                Map.of("skills", List.of("FIND_ENTRANCE"), "intro", "工作日 18 点后")).andExpect(status().isOk());
        JsonNode approved = data(call(operator, post("/api/v1/admin/volunteers/" + id + "/approve"), null)
                .andExpect(status().isOk()));
        assertEquals("APPROVED", approved.get("status").asText());
        assertEquals("VOLUNTEER", approved.get("role").asText());
        assertEquals("平台运营", approved.get("reviewerName").asText());
        // 角色每次请求都从库里读，不用重新登录就能上线；这里直接写入同意记录，不干扰本用例对志愿者审核审计日志的断言
        jdbc.sql("""
                        INSERT INTO user_consent (user_id, scope, policy_version, granted_at)
                        VALUES (:u, 'HELP', 'v1', NOW())
                        ON CONFLICT (user_id, scope) DO UPDATE SET policy_version = 'v1', revoked_at = NULL
                        """).param("u", id).update();
        call(me, post("/api/v1/volunteers/me/online"), Map.of("lng", 121.0, "lat", 31.0, "crs", "WGS84"))
                .andExpect(status().isOk());
        call(me, post("/api/v1/volunteers/me/application"), Map.of("skills", List.of("OTHER")))
                .andExpect(status().isConflict());

        JsonNode suspended = data(call(operator, post("/api/v1/admin/volunteers/" + id + "/suspend"),
                Map.of("comment", "多次接单后爽约")).andExpect(status().isOk()));
        assertEquals("SUSPENDED", suspended.get("status").asText());
        assertEquals("PUBLIC", suspended.get("role").asText());
        assertTrue(!data(call(me, get("/api/v1/volunteers/me/presence"), null)).get("online").asBoolean(),
                "停用时强制下线");
        call(me, post("/api/v1/volunteers/me/online"), Map.of("lng", 121.0, "lat", 31.0, "crs", "WGS84"))
                .andExpect(status().isForbidden());

        assertEquals("VOLUNTEER", data(call(operator, post("/api/v1/admin/volunteers/" + id + "/approve"), null))
                .get("role").asText(), "停用后可以恢复");
        List<String> actions = jdbc.sql("SELECT action FROM audit_log WHERE target_type = 'USER' AND target_id = :id "
                        + "ORDER BY id").param("id", id).query(String.class).list();
        assertEquals(List.of("REJECT_VOLUNTEER", "APPROVE_VOLUNTEER", "SUSPEND_VOLUNTEER", "APPROVE_VOLUNTEER"),
                actions);
    }

    @Test
    @DisplayName("只有公众账号能申请；正在服务的志愿者不能停用")
    void guards() throws Exception {
        call(token("assisted1"), post("/api/v1/volunteers/me/application"), Map.of("skills", List.of("OTHER")))
                .andExpect(status().isForbidden());

        long id = newPublicUser("vserve");
        String vol = token(username(id));
        String operator = token("operator");
        call(vol, post("/api/v1/volunteers/me/application"), Map.of("skills", List.of("CARRY")));
        call(operator, post("/api/v1/admin/volunteers/" + id + "/approve"), null).andExpect(status().isOk());
        double lng = 120.47;
        double lat = 30.23;
        call(vol, put("/api/v1/me/consents/HELP"), Map.of("policyVersion", "v1")).andExpect(status().isOk());
        call(vol, post("/api/v1/volunteers/me/online"), Map.of("lng", lng, "lat", lat + 0.001, "crs", "WGS84"))
                .andExpect(status().isOk());
        long requester = newPublicUser("vreq");
        String req = token(username(requester));
        call(req, put("/api/v1/me/consents/HELP"), Map.of("policyVersion", "v1")).andExpect(status().isOk());
        long helpId = data(call(req, post("/api/v1/help-requests").header("Idempotency-Key", "h-" + UUID.randomUUID()),
                Map.of("lng", lng, "lat", lat, "crs", "WGS84", "needType", "CARRY"))).at("/help/id").asLong();
        call(vol, post("/api/v1/help-requests/" + helpId + "/accept"), null).andExpect(status().isOk());

        call(operator, post("/api/v1/admin/volunteers/" + id + "/suspend"), Map.of()).andExpect(status().isConflict());
        call(req, post("/api/v1/help-requests/" + helpId + "/finish"), null).andExpect(status().isOk());
        call(operator, post("/api/v1/admin/volunteers/" + id + "/suspend"), Map.of()).andExpect(status().isOk());
    }

    // ---- 辅助 ----

    private long newPublicUser(String prefix) {
        String name = prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
        return users.create(name, DEMO_PASSWORD, "测试" + prefix, Role.PUBLIC, null).getId();
    }

    private String username(long id) {
        return users.get(id).getUsername();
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
