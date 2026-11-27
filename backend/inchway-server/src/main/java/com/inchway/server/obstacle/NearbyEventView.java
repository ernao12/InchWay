package com.inchway.server.obstacle;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;

/** 附近的障碍事件（FR-U05）。坐标按请求声明的坐标系返回。 */
@Schema(description = "附近的障碍事件")
public record NearbyEventView(
        @Schema(description = "事件 ID") long id,
        @Schema(description = "类型编码", example = "A01") String typeCode,
        @Schema(description = "类型名称") String typeName,
        @Schema(description = "大类 A–E") String category,
        @Schema(description = "严重等级 1–5") int severity,
        @Schema(description = "状态：ACTIVE 生效、PENDING 待确认") String status,
        @Schema(description = "当前可信度 P(t)，按请求时刻现算") double credibility,
        @Schema(description = "经度") double lng,
        @Schema(description = "纬度") double lat,
        @Schema(description = "坐标系") String crs,
        @Schema(description = "离查询点的距离（米）") double distanceM,
        @Schema(description = "独立上报人数") int reporterCount,
        @Schema(description = "复发次数，≥ 2 即反复点位") int recurrenceCount,
        @Schema(description = "最近一次证据的时间") OffsetDateTime lastEvidenceAt) {
}
