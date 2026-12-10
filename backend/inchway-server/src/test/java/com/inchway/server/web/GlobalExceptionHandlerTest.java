package com.inchway.server.web;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inchway.common.api.ApiResponse;
import com.inchway.server.config.SaTokenConfig;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 参数错误的提示（系统测试缺陷 D-03）：写明是哪个参数，不带框架原文和 Java 类名；
 * 校验注解的默认提示是中文（application.yml 固定了 zh_CN），前面补字段名。
 * 测试类里的嵌套控制器不会被组件扫描收进来（Spring Boot 的 TestTypeExcludeFilter），用 @Import 注册。
 */
@WebMvcTest(controllers = GlobalExceptionHandlerTest.ProbeController.class,
        excludeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = SaTokenConfig.class))
@Import(GlobalExceptionHandlerTest.ProbeController.class)
class GlobalExceptionHandlerTest {

    @Autowired
    private MockMvc mvc;

    enum Shape { CIRCLE, SQUARE }

    record Body(@NotBlank(message = "请填名称") String name, @Size(max = 3) String tag, Shape shape, Integer count) {
    }

    @RestController
    static class ProbeController {
        @GetMapping("/probe/items/{id}")
        ApiResponse<Long> item(@PathVariable long id) {
            return ApiResponse.ok(id, null);
        }

        @GetMapping("/probe/near")
        ApiResponse<Double> near(@RequestParam double lng) {
            return ApiResponse.ok(lng, null);
        }

        @PostMapping("/probe/drafts")
        ApiResponse<String> draft(@RequestHeader("Idempotency-Key") String key) {
            return ApiResponse.ok(key, null);
        }

        @PostMapping("/probe/bodies")
        ApiResponse<String> body(@Valid @RequestBody Body body) {
            return ApiResponse.ok(body.name(), null);
        }
    }

    @Test
    @DisplayName("枚举取值不对：指出字段并列出可选值，不带类名和框架原文")
    void enumValueNamesFieldAndChoices() throws Exception {
        mvc.perform(post("/probe/bodies").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"a\",\"shape\":\"TRIANGLE\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("A0400"))
                .andExpect(jsonPath("$.message").value("字段 shape 的取值不对，可选：CIRCLE、SQUARE"));
    }

    @Test
    @DisplayName("字段类型不对、请求体不是 JSON：只说哪个字段格式不对")
    void unreadableBody() throws Exception {
        mvc.perform(post("/probe/bodies").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"a\",\"count\":\"many\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("字段 count 的格式不对"));
        mvc.perform(post("/probe/bodies").contentType(MediaType.APPLICATION_JSON).content("{name:"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("请求体不是合法的 JSON"));
    }

    @Test
    @DisplayName("路径参数、查询参数、请求头出错：中文写明参数名，不带 Java 类型")
    void parametersAndHeaders() throws Exception {
        mvc.perform(get("/probe/items/abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("参数 id 的格式不对"))
                .andExpect(jsonPath("$.message", not(containsString("java."))));
        mvc.perform(get("/probe/near"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("缺少参数 lng"));
        mvc.perform(post("/probe/drafts"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("缺少请求头 Idempotency-Key"));
    }

    @Test
    @DisplayName("校验注解：自定义提示原样返回；默认提示是中文，前面补字段名")
    void validationMessages() throws Exception {
        mvc.perform(post("/probe/bodies").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\" \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("请填名称"));
        mvc.perform(post("/probe/bodies").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"a\",\"tag\":\"toolong\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("tag 个数必须在0和3之间"));
    }
}
