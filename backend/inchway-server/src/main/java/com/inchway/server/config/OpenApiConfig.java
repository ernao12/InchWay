package com.inchway.server.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.JsonSchema;
import io.swagger.v3.oas.models.media.Schema;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.springdoc.core.customizers.OpenApiCustomizer;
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

    /**
     * 可能为 null 的嵌套对象（如 ReportView.ai，识别中为 null）：swagger-core 在 OpenAPI 3.1 下输出
     * {@code {"type":"null","$ref":…}}，按 3.1 的语义是“既是 null 又是这个对象”，前端生成类型时 null 会丢掉。
     * 改写成 {@code anyOf: [对象, null]}，生成的类型才是 {@code AiView | null}（铁律 6 生成前端类型）。
     */
    @Bean
    public OpenApiCustomizer nullableRefProperties() {
        return openApi -> {
            if (openApi.getComponents() == null || openApi.getComponents().getSchemas() == null) {
                return;
            }
            for (Schema<?> schema : openApi.getComponents().getSchemas().values()) {
                rewriteNullableRefs(schema);
            }
        };
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void rewriteNullableRefs(Schema<?> schema) {
        Map<String, Schema> properties = schema.getProperties();
        if (properties != null) {
            properties.replaceAll((name, p) -> isNullableRef(p) ? anyOfNull(p) : p);
        }
    }

    private static boolean isNullableRef(Schema<?> p) {
        if (p.get$ref() == null) {
            return false;
        }
        return (p.getTypes() != null && p.getTypes().contains("null"))
                || "null".equals(p.getType())
                || Boolean.TRUE.equals(p.getNullable());
    }

    private static Schema<?> anyOfNull(Schema<?> p) {
        Schema<Object> wrapper = new JsonSchema();
        wrapper.setDescription(p.getDescription());
        wrapper.addAnyOfItem(new JsonSchema().$ref(p.get$ref()));
        wrapper.addAnyOfItem(new JsonSchema().types(new LinkedHashSet<>(List.of("null"))));
        return wrapper;
    }
}
