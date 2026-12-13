package com.inchway.server.obstacle;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * 事件可信度时间线（FR-W04，规划 §7.3 的“答辩主图”）：P(t) 曲线、阈值、每条证据的贡献。
 * 曲线由服务端用 fusion-core 同一套衰减公式采样，和融合引擎、数据库函数算出来的完全一致。坐标按请求的坐标系返回。
 */
@Schema(description = "事件可信度时间线")
public record EventTimelineView(
        @Schema(description = "事件") TimelineEvent event,
        @Schema(description = "迟滞阈值") TimelineThresholds thresholds,
        @Schema(description = "P(t) 采样点，按时间排序；证据处有一对同一时刻的点（加证据前、后），画成竖直跳变") List<CurvePoint> curve,
        @Schema(description = "证据，按时间排序") List<TimelineEvidence> evidence,
        @Schema(description = "服务端当前时刻（演示时钟加速时随之变化）") OffsetDateTime now) {

    /** 事件概况。 */
    @Schema(description = "时间线里的事件")
    public record TimelineEvent(
            @Schema(description = "事件 ID") long id,
            @Schema(description = "类型编码") String typeCode,
            @Schema(description = "类型名称") String typeName,
            @Schema(description = "大类 A–E") String category,
            @Schema(description = "严重等级") int severity,
            @Schema(description = "状态") String status,
            @Schema(description = "当前可信度") double credibility,
            @Schema(description = "经度") double lng,
            @Schema(description = "纬度") double lat,
            @Schema(description = "坐标系") String crs,
            @Schema(description = "证据条数") int evidenceCount,
            @Schema(description = "独立上报人数") int reporterCount,
            @Schema(description = "复发次数") int recurrenceCount,
            @Schema(description = "首次发现时间") OffsetDateTime firstSeenAt,
            @Schema(description = "最近一次证据的时间") OffsetDateTime lastEvidenceAt,
            @Schema(description = "预计结束时间（如施工期限），到期前不衰减", nullable = true) OffsetDateTime expectedEndAt,
            @Schema(description = "解析求出的下一次状态检查时刻（活事件才有）", nullable = true) OffsetDateTime nextTransitionAt,
            @Schema(description = "类型半衰期（小时）；null 表示永久类型，不衰减", nullable = true) Double halfLifeHours,
            @Schema(description = "类型先验 π，衰减的终点") double prior) {
    }

    /** 迟滞阈值（规划 §6.2.4）。 */
    @Schema(description = "迟滞阈值")
    public record TimelineThresholds(
            @Schema(description = "待确认升为生效", example = "0.75") double on,
            @Schema(description = "生效跌破后降为待确认", example = "0.6") double keep,
            @Schema(description = "跌破后失效", example = "0.4") double off) {
    }

    /** 曲线上的一个点。 */
    @Schema(description = "可信度曲线上的点")
    public record CurvePoint(
            @Schema(description = "时刻") OffsetDateTime t,
            @Schema(description = "可信度 P(t)") double p) {
    }

    /** 一条证据及其贡献。 */
    @Schema(description = "时间线里的证据")
    public record TimelineEvidence(
            @Schema(description = "证据 ID") long id,
            @Schema(description = "REPORT 上报、CONFIRM 确认、DENY 否认、REVIEW_APPROVE 复核通过、REVIEW_REJECT 复核驳回、ORDER_RESOLVED 工单验收")
            String kind,
            @Schema(description = "时刻") OffsetDateTime createdAt,
            @Schema(description = "本条证据带来的对数几率变化 Δℓ（已截断）") double deltaLogOdds,
            @Schema(description = "加这条证据前的可信度（已衰减到这一刻）") double credibilityBefore,
            @Schema(description = "加这条证据后的可信度") double credibilityAfter,
            @Schema(description = "处理后的事件状态") String statusAfter,
            @Schema(description = "提供证据的用户的信誉；复核、验收类为 null", nullable = true) Double reliability,
            @Schema(description = "校准后的 AI 概率，只有上报有", nullable = true) Double aiProb,
            @Schema(description = "多样性折扣后的权重") double weight,
            @Schema(description = "对应的上报 ID", nullable = true) Long reportId,
            @Schema(description = "提供证据的用户显示名；复核、验收类为 null", nullable = true) String userName) {
    }
}
