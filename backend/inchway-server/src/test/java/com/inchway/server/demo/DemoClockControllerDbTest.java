package com.inchway.server.demo;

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
import org.springframework.test.web.servlet.MockMvc;

/** 演示时钟接口：测试配置里没有启用演示时钟（与生产一致），检查状态、权限和“未启用”提示。启用后的换算见 DemoClockTest。 */
@RequiresDatabase
class DemoClockControllerDbTest extends AbstractDbTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Test
    @DisplayName("没启用时状态为 enabled=false、×1；调整接口只给运营和超级管理员，未启用时返回参数错误")
    void disabledByDefault() throws Exception {
        String reviewer = token("reviewer");
        mvc.perform(get("/api/v1/admin/demo-clock").header("Authorization", reviewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false))
                .andExpect(jsonPath("$.data.speed").value(1));
        mvc.perform(get("/api/v1/admin/demo-clock").header("Authorization", token("public1")))
                .andExpect(status().isForbidden());

        String body = mapper.writeValueAsString(Map.of("speed", 3600));
        mvc.perform(post("/api/v1/admin/demo-clock").header("Authorization", reviewer)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        String operator = token("operator");
        mvc.perform(post("/api/v1/admin/demo-clock").header("Authorization", operator)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("演示时钟没有启用（设置 DEMO_CLOCK_ENABLED=true 后重启服务端）"));
        mvc.perform(post("/api/v1/admin/demo-clock").header("Authorization", operator)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"speed\":0}"))
                .andExpect(status().isBadRequest());
    }

    private String token(String username) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("username", username, "password", DEMO_PASSWORD))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return "Bearer " + mapper.readTree(body).at("/data/token").asText();
    }
}
