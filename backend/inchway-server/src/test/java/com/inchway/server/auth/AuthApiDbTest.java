package com.inchway.server.auth;

import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.RequiresDatabase;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** 登录鉴权端到端：演示账号、令牌、路由鉴权、角色。 */
@RequiresDatabase
class AuthApiDbTest extends AbstractDbTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private JdbcClient jdbc;

    @Test
    @DisplayName("演示账号登录拿到 Bearer 令牌，带令牌能查当前用户")
    void loginAndMe() throws Exception {
        login("admin", DEMO_PASSWORD)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("00000"))
                .andExpect(jsonPath("$.data.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.data.user.role").value("SUPER_ADMIN"));

        mvc.perform(get("/api/v1/auth/me").header("Authorization", bearer("public1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value("public1"))
                .andExpect(jsonPath("$.data.displayName").value("小李"))
                .andExpect(jsonPath("$.data.passwordHash").doesNotExist());
    }

    @Test
    @DisplayName("密码错误和用户不存在返回同样的 A0210，不暴露用户名是否存在")
    void loginFailuresLookTheSame() throws Exception {
        login("admin", "wrong-password")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("A0210"))
                .andExpect(jsonPath("$.message").value("用户名或密码错误"));
        login("no-such-user", "whatever")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("A0210"))
                .andExpect(jsonPath("$.message").value("用户名或密码错误"));
    }

    @Test
    @DisplayName("参数校验失败返回 A0400 和字段提示：自定义提示原样返回，默认提示是中文并带字段名")
    void validatesLoginBody() throws Exception {
        login("", "x")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("A0400"))
                .andExpect(jsonPath("$.message").value("用户名不能为空"));
        // 不带 Accept-Language 也是中文（spring.web.locale 固定为 zh_CN，系统测试缺陷 D-03）
        login("u".repeat(33), "x")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("A0400"))
                .andExpect(jsonPath("$.message").value("username 个数必须在0和32之间"));
    }

    @Test
    @DisplayName("受保护的接口不带令牌返回 A0301；公开接口不用登录")
    void protectedEndpointsNeedLogin() throws Exception {
        mvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("A0301"));
        mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer not-a-real-token"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/obstacle-types"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("管理端接口：公众和求助用户被拒（A0312），管理员可以分页查用户")
    void adminApiRequiresAdminRole() throws Exception {
        for (String user : new String[] {"public1", "assisted1", "volunteer1"}) {
            mvc.perform(get("/api/v1/admin/users").header("Authorization", bearer(user)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("A0312"));
        }
        mvc.perform(get("/api/v1/admin/users?page=1&size=5").header("Authorization", bearer("admin")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total", greaterThanOrEqualTo(10)))
                .andExpect(jsonPath("$.data.records.length()").value(5));
        // 用户列表只对运营和超级管理员开放（v1.27），审核员会先被拒（403），所以用运营测分页参数校验
        mvc.perform(get("/api/v1/admin/users?size=500").header("Authorization", bearer("operator")))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("注销后令牌失效")
    void logoutInvalidatesToken() throws Exception {
        String token = bearer("public2");
        mvc.perform(post("/api/v1/auth/logout").header("Authorization", token)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/auth/me").header("Authorization", token)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("密码以 BCrypt 哈希保存，处置单位账号都属于某个组织")
    void passwordsAreHashedAndHandlersHaveOrgs() {
        String hash = jdbc.sql("SELECT password_hash FROM sys_user WHERE username = 'admin'").query(String.class).single();
        assertTrue(hash.startsWith("$2"), "应为 BCrypt 哈希");
        assertNotEquals(DEMO_PASSWORD, hash);
        Long orphanHandlers = jdbc.sql("SELECT count(*) FROM sys_user WHERE role = 'ORG_HANDLER' AND org_id IS NULL")
                .query(Long.class).single();
        assertTrue(orphanHandlers == 0);
    }

    private ResultActions login(String username, String password) throws Exception {
        return mvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("username", username, "password", password))));
    }

    private String bearer(String username) throws Exception {
        String body = login(username, DEMO_PASSWORD).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return "Bearer " + mapper.readTree(body).at("/data/token").asText();
    }
}
