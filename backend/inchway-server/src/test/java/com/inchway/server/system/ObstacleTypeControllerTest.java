package com.inchway.server.system;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.server.config.SaTokenConfig;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 接口层（不连数据库，CI 上也能跑）：统一响应、追踪号、异常处理。
 * 鉴权拦截器在这里排除掉，鉴权行为由 AuthApiDbTest 在完整上下文里测。
 */
@WebMvcTest(controllers = ObstacleTypeController.class,
        excludeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = SaTokenConfig.class))
class ObstacleTypeControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private ObstacleTypeRepository repository;

    @Test
    @DisplayName("成功时返回统一响应，并沿用客户端传来的追踪号")
    void wrapsDataInEnvelope() throws Exception {
        given(repository.findAll()).willReturn(List.of(new ObstacleTypeView("A01", "A", "盲道被车辆占压",
                "共享单车、电动车停在盲道上", 3, 2.0, 0.3, true, Map.of("VI", 3))));

        mvc.perform(get("/api/v1/obstacle-types").header("X-Trace-Id", "trace-from-client-01"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Trace-Id", "trace-from-client-01"))
                .andExpect(jsonPath("$.code").value("00000"))
                .andExpect(jsonPath("$.message").value("成功"))
                .andExpect(jsonPath("$.traceId").value("trace-from-client-01"))
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].profileEffect.VI").value(3));
    }

    @Test
    @DisplayName("业务异常按错误码返回对应的 HTTP 状态")
    void bizExceptionUsesItsCode() throws Exception {
        given(repository.findAll()).willThrow(new BizException(ErrorCode.NOT_FOUND, "分类表为空"));

        mvc.perform(get("/api/v1/obstacle-types"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("A0404"))
                .andExpect(jsonPath("$.message").value("分类表为空"));
    }

    @Test
    @DisplayName("未预料的异常返回 B0001，不向客户端暴露内部信息")
    void unexpectedErrorIsHidden() throws Exception {
        given(repository.findAll()).willThrow(new IllegalStateException("连接池耗尽：内部细节"));

        mvc.perform(get("/api/v1/obstacle-types"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("B0001"))
                .andExpect(content().string(not(containsString("内部细节"))));
    }

    @Test
    @DisplayName("非法的追踪号不被沿用，改为新生成")
    void rejectsUnsafeTraceId() throws Exception {
        given(repository.findAll()).willReturn(List.of());

        mvc.perform(get("/api/v1/obstacle-types").header("X-Trace-Id", "<script>"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Trace-Id", org.hamcrest.Matchers.matchesPattern("[0-9a-f]{32}")));
    }

    @Test
    @DisplayName("不存在的路径返回 A0404")
    void unknownPathIsNotFound() throws Exception {
        mvc.perform(get("/api/v1/no-such-thing"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("A0404"));
    }
}
