package com.inchway.server.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** OpenAPI 文档信息：/v3/api-docs、/swagger-ui.html（规划 §4.6 契约优先）。 */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfig {

    @Bean
    public OpenAPI inchwayOpenApi() {
        return new OpenAPI().info(new Info()
                .title("寸步无碍 API")
                .version("v1")
                .description("统一响应 {code, message, data, traceId}；坐标参数 crs=GCJ02|WGS84（默认 GCJ02）"));
    }
}
