package com.inchway.server.system;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.RequiresDatabase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

/** GET /api/v1/obstacle-types 端到端：接口 → 仓储 → 测试库里的种子数据。 */
@RequiresDatabase
class ObstacleTypeApiDbTest extends AbstractDbTest {

    @Autowired
    private MockMvc mvc;

    @Test
    @DisplayName("返回 20 个类型，画像影响按固定顺序，统一响应带 traceId")
    void listsAllTypes() throws Exception {
        mvc.perform(get("/api/v1/obstacle-types"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Trace-Id", matchesPattern("[0-9a-f]{32}")))
                .andExpect(jsonPath("$.code").value("00000"))
                .andExpect(jsonPath("$.traceId", matchesPattern("[0-9a-f]{32}")))
                .andExpect(jsonPath("$.data", hasSize(20)))
                .andExpect(jsonPath("$.data[0].code").value("A01"))
                .andExpect(jsonPath("$.data[0].halfLifeHours").value(2.0))
                .andExpect(jsonPath("$.data[?(@.code == 'A03')].halfLifeHours").value((Object) null))
                .andExpect(jsonPath("$.data[?(@.code == 'C02')].profileEffect.VI").value("BLOCK"))
                .andExpect(jsonPath("$.data[?(@.code == 'B02')].profileEffect.WC_M").value("SLOPE_RULE"))
                .andExpect(jsonPath("$.data[?(@.code == 'D02')].affectsRouting").value(false));
    }

    @Test
    @DisplayName("OpenAPI 文档里有这个接口")
    void documentedInOpenApi() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/obstacle-types'].get.summary").value("列出全部障碍类型"));
    }
}
