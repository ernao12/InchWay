package com.inchway.server.obstacle;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;

/** 管理端地图上的一个事件点（FR-W02）。坐标按请求声明的坐标系返回。 */
@Schema(description = "地图上的障碍事件")
public record MapEventView(
        @Schema(description = "事件 ID") long id,
        @Schema(description = "类型编码", example = "A01") String typeCode,
        @Schema(description = "类型名称") String typeName,
        @Schema(description = "大类 A–E") String category,
        @Schema(description = "严重等级 1–5") int severity,
        @Schema(description = "状态：ACTIVE 生效、PENDING 待确认") String status,
        @Schema(description = "当前可信度 P(t)") double credibility,
        @Schema(description = "经度") double lng,
        @Schema(description = "纬度") double lat,
        @Schema(description = "独立上报人数") int reporterCount,
        @Schema(description = "复发次数，≥ 2 即反复点位") int recurrenceCount,
        @Schema(description = "首次发现时间") OffsetDateTime firstSeenAt,
        @Schema(description = "最近一次证据的时间") OffsetDateTime lastEvidenceAt) {
}
