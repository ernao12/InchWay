package com.inchway.server.stats;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;

/**
 * 反复点位榜的一行：复发次数 ≥ 2（同一位置出现 3 次及以上，规划 §6.2.1）的位置，取每条复发链上最新的事件。
 */
@Schema(description = "反复点位榜的一行")
public record RecurrentPoint(
        @Schema(description = "这条复发链上最新的事件") long eventId,
        @Schema(description = "类型编码") String typeCode,
        @Schema(description = "类型名称") String typeName,
        @Schema(description = "最新事件的状态") String status,
        @Schema(description = "复发次数") int recurrenceCount,
        @Schema(description = "最新事件的首次发现时间") OffsetDateTime firstSeenAt,
        @Schema(description = "经度（按 crs）") double lng,
        @Schema(description = "纬度（按 crs）") double lat) {
}
