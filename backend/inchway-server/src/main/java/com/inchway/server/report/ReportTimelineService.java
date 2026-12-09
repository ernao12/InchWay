package com.inchway.server.report;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * 上报的状态时间线（FR-U04）：把上报、复核任务、事件状态变化、工单流转按时间串起来。
 *
 * <p>合并进已有事件的上报，只展示提交之后的事件变化；别人的上报怎么复核的不展示。
 * 不展示审核员、处置人员的身份和处理说明，复核原因里也不展示“上报者信誉偏低”。
 */
@Service
public class ReportTimelineService {

    /** 同一时刻的几步按这个先后排：复核结论引起事件状态变化，事件生效引起建工单，验收通过引起办结。 */
    private enum Kind {
        UPLOAD, AI, SUBMIT, REVIEW_DECIDED, EVENT, REVIEW_CREATED, ORDER, EVENT_RESOLVED
    }

    private record Entry(OffsetDateTime sortAt, Kind kind, int seq, ReportTimelineView.Step step) {
    }

    private static final Set<String> SUBMITTED_STATUSES = Set.of("IN_REVIEW", "SUBMITTED", "MERGED", "REJECTED");

    /** 给上报者看的复核原因；LOW_REPUTATION（信誉偏低）不展示。 */
    private static final Map<String, String> REASONS = Map.of(
            "AI_FAILED", "AI 识别失败",
            "HIGH_SEVERITY", "严重等级高",
            "UNCERTAIN", "可信度还不确定",
            "TYPE_CHANGED", "选的类型和 AI 建议的不同");

    private final ReportService reportService;
    private final ReportRepository reports;
    private final ReportTimelineRepository timeline;
    private final AiViewMapper aiViews;

    public ReportTimelineService(ReportService reportService, ReportRepository reports,
                                 ReportTimelineRepository timeline, AiViewMapper aiViews) {
        this.reportService = reportService;
        this.reports = reports;
        this.timeline = timeline;
        this.aiViews = aiViews;
    }

    public ReportTimelineView timeline(long reportId, long viewerId) {
        ReportRepository.ReportRow r = reportService.findVisible(reportId, viewerId);
        List<Entry> entries = new ArrayList<>();
        // 以前的数据没有记 AI 完成和提交的时刻：排序时沿用上一步的时刻，保持先后
        OffsetDateTime last = r.createdAt();
        add(entries, last, r.createdAt(), Kind.UPLOAD, "上传照片", "建立草稿，等 AI 识别");

        ReportView.AiView ai = aiViews.toView(r.aiResult());
        if (ai != null) {
            last = r.aiDoneAt() != null ? r.aiDoneAt() : last;
            add(entries, last, r.aiDoneAt(), Kind.AI, ai.failed() ? "AI 识别失败" : "AI 初筛完成", aiDetail(ai));
        }

        List<ReportTimelineRepository.ReviewRow> reviews = timeline.reviews(r.id(), r.eventId());
        boolean viaReview = reviews.stream()
                .anyMatch(t -> "REPORT".equals(t.targetType()) && t.reportId() == r.id());
        if (SUBMITTED_STATUSES.contains(r.status())) {
            last = r.submittedAt() != null ? r.submittedAt() : last;
            add(entries, last, r.submittedAt(), Kind.SUBMIT, "提交上报", submitDetail(r, viaReview));
        }

        // 合并进已有事件之前的事，和这条上报无关
        OffsetDateTime cutoff = r.submittedAt() != null ? r.submittedAt() : r.createdAt();
        for (ReportTimelineRepository.ReviewRow t : reviews) {
            boolean own = t.reportId() == r.id();
            boolean reportTask = "REPORT".equals(t.targetType());
            if (own || !t.createdAt().isBefore(cutoff)) {
                add(entries, t.createdAt(), t.createdAt(), Kind.REVIEW_CREATED,
                        reportTask ? "进入人工复核" : "事件进入人工复核", own ? reasonText(t.reasons()) : null);
            }
            if (t.decision() != null && t.decidedAt() != null && (own || !t.decidedAt().isBefore(cutoff))) {
                add(entries, t.decidedAt(), t.decidedAt(), Kind.REVIEW_DECIDED, decisionTitle(t),
                        decisionDetail(t, r));
            }
        }

        String eventStatus = null;
        if (r.eventId() != null) {
            for (ReportTimelineRepository.StatusRow s : timeline.statusChanges(r.eventId())) {
                if (!s.at().isBefore(cutoff)) {
                    add(entries, s.at(), s.at(), "RESOLVED".equals(s.toStatus()) ? Kind.EVENT_RESOLVED : Kind.EVENT,
                            eventTitle(s), eventDetail(s.toStatus()));
                }
            }
            for (ReportTimelineRepository.OrderLogRow l : timeline.orderLogs(r.eventId())) {
                if (!l.at().isBefore(cutoff)) {
                    add(entries, l.at(), l.at(), Kind.ORDER, orderTitle(l.action()), orderDetail(l));
                }
            }
            eventStatus = timeline.eventStatus(r.eventId()).orElse(null);
        }

        List<ReportTimelineView.Step> steps = entries.stream()
                .sorted(Comparator.comparing(Entry::sortAt).thenComparing(Entry::kind).thenComparingInt(Entry::seq))
                .map(Entry::step)
                .toList();
        long detours = r.eventId() == null ? 0 : reports.detourCounts(List.of(r.id())).getOrDefault(r.id(), 0L);
        return new ReportTimelineView(r.id(), r.status(), r.eventId(), eventStatus, detours, steps);
    }

    private static void add(List<Entry> entries, OffsetDateTime sortAt, OffsetDateTime at, Kind kind, String title,
                            String detail) {
        entries.add(new Entry(sortAt, kind, entries.size(), new ReportTimelineView.Step(at, stage(kind), title, detail)));
    }

    private static String stage(Kind kind) {
        return switch (kind) {
            case UPLOAD -> "UPLOAD";
            case AI -> "AI";
            case SUBMIT -> "SUBMIT";
            case REVIEW_CREATED, REVIEW_DECIDED -> "REVIEW";
            case EVENT, EVENT_RESOLVED -> "EVENT";
            case ORDER -> "ORDER";
        };
    }

    private String aiDetail(ReportView.AiView ai) {
        if (ai.failed()) {
            return "提交后转人工复核";
        }
        String pct = ai.obstacleProb() == null ? null
                : String.format(Locale.ROOT, "%.0f%%", ai.obstacleProb() * 100);
        if (Boolean.FALSE.equals(ai.obstaclePresent())) {
            return pct == null ? "照片里没看出明显的障碍" : "照片里没看出明显的障碍（有障碍的概率 " + pct + "）";
        }
        String type = ai.typeCode() == null ? null
                : timeline.typeName(ai.typeCode()).map(n -> ai.typeCode() + " " + n).orElse(ai.typeCode());
        if (type == null) {
            return pct == null ? null : "有障碍的概率 " + pct;
        }
        return "识别为「" + type + "」" + (pct == null ? "" : "，有障碍的概率 " + pct);
    }

    private static String submitDetail(ReportRepository.ReportRow r, boolean viaReview) {
        if (viaReview) {
            return "AI 识别失败，先转人工复核，通过后才参与融合";
        }
        if (r.eventId() == null) {
            return null;
        }
        return switch (r.status()) {
            case "SUBMITTED" -> "新建事件 #" + r.eventId();
            case "MERGED" -> "和附近的同类上报合并到事件 #" + r.eventId();
            default -> "融合进事件 #" + r.eventId();
        };
    }

    private static String reasonText(List<String> reasons) {
        String text = reasons.stream().map(REASONS::get).filter(s -> s != null).collect(Collectors.joining("、"));
        return text.isEmpty() ? null : "原因：" + text;
    }

    private static String decisionTitle(ReportTimelineRepository.ReviewRow t) {
        boolean reportTask = "REPORT".equals(t.targetType());
        if ("REJECT".equals(t.decision())) {
            return reportTask ? "复核未通过" : "事件复核未通过";
        }
        return reportTask ? "复核通过" : "事件复核通过";
    }

    private static String decisionDetail(ReportTimelineRepository.ReviewRow t, ReportRepository.ReportRow r) {
        boolean reportTask = "REPORT".equals(t.targetType());
        if ("REJECT".equals(t.decision())) {
            return reportTask ? "审核员认为这条上报不成立" : "审核员认为这处障碍不成立";
        }
        if (!reportTask || t.eventId() == null) {
            return "审核员确认了这处障碍";
        }
        if ("MERGE".equals(t.decision()) || "MERGED".equals(r.status())) {
            return "合并到事件 #" + t.eventId();
        }
        return "SUBMITTED".equals(r.status()) ? "新建事件 #" + t.eventId() : "融合进事件 #" + t.eventId();
    }

    private static String eventTitle(ReportTimelineRepository.StatusRow s) {
        boolean created = s.fromStatus() == null;
        return switch (s.toStatus()) {
            case "PENDING" -> created ? "事件建立（疑似）" : "ACTIVE".equals(s.fromStatus()) ? "事件降为疑似" : "事件疑似";
            case "ACTIVE" -> created ? "事件建立并生效" : "事件生效";
            case "EXPIRED" -> "事件失效";
            case "REJECTED" -> "事件驳回";
            case "RESOLVED" -> "整改办结";
            default -> "事件状态变为 " + s.toStatus();
        };
    }

    private static String eventDetail(String status) {
        return switch (status) {
            case "PENDING" -> "等更多人确认；确认前路线规划会尽量绕开";
            case "ACTIVE" -> "路线规划会绕开或提示这处障碍";
            case "EXPIRED" -> "可信度降到失效线以下（时间久了，或有人反馈已经没了），不再影响路线";
            case "REJECTED" -> "复核认定不成立，不再影响路线";
            case "RESOLVED" -> "处置单位整改完成并通过验收";
            default -> null;
        };
    }

    private static String orderTitle(String action) {
        return switch (action) {
            case "CREATE" -> "生成整改工单";
            case "DISPATCH" -> "派单";
            case "RETURN" -> "处置单位退回，等重新派单";
            case "ACCEPT" -> "处置单位接单";
            case "START" -> "开始整改";
            case "RECTIFY" -> "整改完成，等验收";
            case "VERIFY_PASS" -> "验收通过";
            case "VERIFY_FAIL" -> "验收未通过，继续整改";
            case "CANCEL" -> "工单取消";
            default -> "工单：" + action;
        };
    }

    private static String orderDetail(ReportTimelineRepository.OrderLogRow l) {
        return "DISPATCH".equals(l.action()) && l.orgName() != null ? "派给" + l.orgName() : null;
    }
}
