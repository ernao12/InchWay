package com.inchway.server.system;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Map;

/** 障碍类型（分类表，规划 §3.3）的接口视图。 */
@Schema(description = "障碍类型及其融合、路由参数")
public record ObstacleTypeView(
        @Schema(description = "类型编码", example = "A01") String code,
        @Schema(description = "大类：A 盲道类、B 坡道与高差类、C 通行空间类、D 设施状态类、E 其他", example = "A")
        String category,
        @Schema(description = "名称", example = "盲道被车辆占压") String name,
        @Schema(description = "典型场景", example = "共享单车、电动车停在盲道上", nullable = true) String example,
        @Schema(description = "默认严重等级 1–5", example = "3") int defaultSeverity,
        @Schema(description = "半衰期（小时）；null 表示永久类型，不衰减", example = "2", nullable = true) Double halfLifeHours,
        @Schema(description = "类型先验 π", example = "0.3") double prior,
        @Schema(description = "是否影响路由（如 D02 无障碍卫生间只是设施属性）") boolean affectsRouting,
        @Schema(description = "各出行画像的影响，按 WC_M、WC_E、STR、LUG、VI、ELD 排列：数字为代价倍率，"
                + "BLOCK 为不可通行，SLOPE_RULE 为按坡度规则（附录 A）")
        Map<String, Object> profileEffect) {
}
