package com.inchway.server.user;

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
import java.util.HashMap;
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

/** 用户与角色（/system/users 简版）。被修改的账号都是测试里新建的，不动其他测试依赖的演示账号。 */
@RequiresDatabase
class AdminUserDbTest extends AbstractDbTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private UserService users;

    @Autowired
    private JdbcClient jdbc;

    @Test
    @DisplayName("运营能看、只有超级管理员能改；按角色和关键字筛选；不能改自己")
    void listAndPermissions() throws Exception {
        String admin = token("admin");
        String operator = token("operator");
        JsonNode volunteers = data(call(operator, get("/api/v1/admin/users").param("role", "VOLUNTEER"), null)
                .andExpect(status().isOk()));
        assertTrue(volunteers.get("total").asLong() >= 2);
        volunteers.get("records").forEach(u -> assertEquals("VOLUNTEER", u.get("role").asText()));
        JsonNode lin = data(call(admin, get("/api/v1/admin/users").param("keyword", "林阿"), null));
        assertEquals("assisted1", lin.at("/records/0/username").asText());
        JsonNode handler = data(call(admin, get("/api/v1/admin/users").param("keyword", "handler-city"), null));
        assertEquals("演示市政处置中心", handler.at("/records/0/orgName").asText());

        call(token("reviewer"), get("/api/v1/admin/users"), null).andExpect(status().isForbidden());
        long target = newPublicUser("ru");
        call(operator, put("/api/v1/admin/users/" + target + "/role"), Map.of("role", "REVIEWER"))
                .andExpect(status().isForbidden());
        long adminId = users.findByUsername("admin").orElseThrow().getId();
        call(admin, put("/api/v1/admin/users/" + adminId + "/role"), Map.of("role", "OPERATOR"))
                .andExpect(status().isConflict());
        call(admin, post("/api/v1/admin/users/" + adminId + "/disable"), null).andExpect(status().isConflict());
    }

    @Test
    @DisplayName("改成处置单位要选组织；改成志愿者资格记为已通过，改走时资格停用；都记审计日志")
    void changeRole() throws Exception {
        String admin = token("admin");
        long target = newPublicUser("rc");
        call(admin, put("/api/v1/admin/users/" + target + "/role"), Map.of("role", "ORG_HANDLER"))
                .andExpect(status().isBadRequest());
        long orgId = jdbc.sql("SELECT id FROM sys_org WHERE name = '演示物业公司'").query(Long.class).single();
        Map<String, Object> body = new HashMap<>();
        body.put("role", "ORG_HANDLER");
        body.put("orgId", orgId);
        call(admin, put("/api/v1/admin/users/" + target + "/role"), body).andExpect(status().isOk());
        JsonNode u = data(call(admin, get("/api/v1/admin/users").param("keyword", users.get(target).getUsername()),
                null)).at("/records/0");
        assertEquals("ORG_HANDLER", u.get("role").asText());
        assertEquals("演示物业公司", u.get("orgName").asText());

        call(admin, put("/api/v1/admin/users/" + target + "/role"), Map.of("role", "VOLUNTEER"))
                .andExpect(status().isOk());
        assertEquals("APPROVED", volunteerStatus(target));
        assertTrue(users.get(target).getOrgId() == null, "离开处置单位角色时清空组织");
        call(admin, put("/api/v1/admin/users/" + target + "/role"), Map.of("role", "PUBLIC"))
                .andExpect(status().isOk());
        assertEquals("SUSPENDED", volunteerStatus(target));
        assertEquals(3, jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'CHANGE_ROLE' AND target_id = :id")
                .param("id", target).query(Long.class).single());
    }

    @Test
    @DisplayName("停用后登录被拒、已登录的令牌失效；启用后能重新登录")
    void disableAndEnable() throws Exception {
        String admin = token("admin");
        long target = newPublicUser("rd");
        String name = users.get(target).getUsername();
        String targetToken = token(name);
        call(targetToken, get("/api/v1/auth/me"), null).andExpect(status().isOk());

        call(admin, post("/api/v1/admin/users/" + target + "/disable"), null).andExpect(status().isOk());
        call(targetToken, get("/api/v1/auth/me"), null).andExpect(status().isUnauthorized());
        login(name).andExpect(status().isForbidden());

        call(admin, post("/api/v1/admin/users/" + target + "/enable"), null).andExpect(status().isOk());
        login(name).andExpect(status().isOk());
    }

    // ---- 辅助 ----

    private String volunteerStatus(long userId) {
        return jdbc.sql("SELECT status FROM volunteer WHERE user_id = :id").param("id", userId)
                .query(String.class).single();
    }

    private long newPublicUser(String prefix) {
        String name = prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
        return users.create(name, DEMO_PASSWORD, "测试" + prefix, Role.PUBLIC, null).getId();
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

    private ResultActions login(String username) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("username", username, "password", DEMO_PASSWORD))));
    }

    private String token(String username) throws Exception {
        String body = login(username).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return "Bearer " + mapper.readTree(body).at("/data/token").asText();
    }
}
