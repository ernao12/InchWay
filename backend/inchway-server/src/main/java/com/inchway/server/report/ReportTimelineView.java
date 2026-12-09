package com.inchway.server.report;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;
import java.util.List;

/** 上报的状态时间线（FR-U04）：AI 初筛 → 提交 → 复核 → 事件生效或失效 → 派单 → 整改 → 办结。 */
@Schema(description = "上报的状态时间线")
public record ReportTimelineView(
        @Schema(description = "上报 ID") long reportId,
        @Schema(description = "上报状态") String status,
        @Schema(description = "融合进的事件；还没融合时为 null", nullable = true) Long eventId,
        @Schema(description = "事件现在的状态：PENDING 疑似、ACTIVE 生效、EXPIRED 失效、REJECTED 驳回、RESOLVED 办结",
                nullable = true) String eventStatus,
        @Schema(description = "这条上报帮助路线绕开障碍的次数") long detourCount,
        @Schema(description = "各步，按时间先后") List<Step> steps) {

    /** 时间线的一步（接口文档里叫 ReportTimelineStep，免得和别处的 Step 重名）。 */
    @Schema(name = "ReportTimelineStep", description = "上报时间线的一步")
    public record Step(
            @Schema(description = "时刻；以前的数据没记时为 null", nullable = true) OffsetDateTime at,
            @Schema(description = "阶段：UPLOAD 上传、AI 初筛、SUBMIT 提交、REVIEW 人工复核、EVENT 事件状态、ORDER 整改工单")
            String stage,
            @Schema(description = "标题", example = "生效") String title,
            @Schema(description = "说明", nullable = true) String detail) {
    }
}
