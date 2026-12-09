package com.inchway.server.report;

import io.swagger.v3.oas.annotations.media.Schema;

/** “我的上报”页顶部的汇总（FR-U04）。 */
@Schema(description = "我的上报汇总")
public record MyReportSummary(
        @Schema(description = "上报条数（含草稿）") long reportCount,
        @Schema(description = "合计帮助路线绕开障碍的次数：融合进的事件在提交之后被路线绕开的次数，同一次绕行只算一次")
        long detourCount) {
}
