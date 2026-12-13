package com.inchway.server.config;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inchway.server.support.AbstractDbTest;
import com.inchway.server.support.RequiresDatabase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

/** OpenAPI 文档的形状：前端类型由它生成（铁律 6），可空性写错会让前端类型说谎。 */
@RequiresDatabase
class OpenApiDocDbTest extends AbstractDbTest {

    @Autowired
    private MockMvc mvc;

    @Test
    @DisplayName("可能为 null 的嵌套对象写成 anyOf [对象, null]")
    void nullableNestedObjectUsesAnyOf() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.components.schemas.ReportView.properties.ai.anyOf[0]['$ref']")
                        .value("#/components/schemas/AiView"))
                .andExpect(jsonPath("$.components.schemas.ReportView.properties.ai.anyOf[1].type").value("null"))
                .andExpect(jsonPath("$.components.schemas.ReportView.properties.ai.description")
                        .value("AI 识别结果；识别中为 null"));
    }
}
