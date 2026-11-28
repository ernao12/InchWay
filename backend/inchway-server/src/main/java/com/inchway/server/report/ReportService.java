package com.inchway.server.report;

import cn.dev33.satoken.stp.StpUtil;
import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.api.PageResult;
import com.inchway.common.geo.CoordTransformer;
import com.inchway.common.geo.Crs;
import com.inchway.common.geo.LngLat;
import com.inchway.server.media.MediaService;
import com.inchway.server.media.ObjectStorage;
import com.inchway.server.media.StorageProperties;
import com.inchway.server.media.StoredMedia;
import com.inchway.server.obstacle.EventRepository;
import com.inchway.server.obstacle.FusionOutcome;
import com.inchway.server.obstacle.FusionService;
import com.inchway.server.obstacle.ReputationRepository;
import com.inchway.server.review.ReviewPolicy;
import com.inchway.server.review.ReviewReason;
import com.inchway.server.review.ReviewRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 随手拍上报（FR-U02，规划 §4.6）：上传照片建草稿 → 后台 AI 识别 → 用户确认或修正后提交 → 融合进事件。
 * 坐标在这里转成 WGS-84 入库（铁律 1），返回时再转回客户端声明的坐标系。
 *
 * <p>提交时按规划 §4.8(a) 判断是否进人工复核队列：AI 识别失败的上报直接进队列、审核通过前不融合（规划 v1.14）；
 * 其他上报先融合，命中条件的再进队列。
 */
@Service
public class ReportService {

    /** 预计结束日期按北京时间当天结束计算。 */
    static final ZoneId CHINA = ZoneId.of("Asia/Shanghai");

    private static final Set<String> REVIEWER_ROLES = Set.of("SUPER_ADMIN", "OPERATOR", "REVIEWER");

    private final ReportRepository reports;
    private final MediaService media;
    private final ObjectStorage storage;
    private final StorageProperties storageProperties;
    private final ReportAiProcessor aiProcessor;
    private final FusionService fusion;
    private final EventRepository events;
    private final ReputationRepository reputations;
    private final ReviewRepository reviews;
    private final AiViewMapper aiViews;
    private final TransactionTemplate tx;
    private final Clock clock;

    public ReportService(ReportRepository reports, MediaService media, ObjectStorage storage,
                         StorageProperties storageProperties, ReportAiProcessor aiProcessor, FusionService fusion,
                         EventRepository events, ReputationRepository reputations, ReviewRepository reviews,
                         AiViewMapper aiViews, TransactionTemplate tx, Clock clock) {
        this.reports = reports;
        this.media = media;
        this.storage = storage;
        this.storageProperties = storageProperties;
        this.aiProcessor = aiProcessor;
        this.fusion = fusion;
        this.events = events;
        this.reputations = reputations;
        this.reviews = reviews;
        this.aiViews = aiViews;
        this.tx = tx;
        this.clock = clock;
    }

    /** 预计结束日期 → 北京时间那天结束的时刻；没填时为 null。 */
    public static Instant expectedEndInstant(LocalDate endDate) {
        return endDate == null ? null : endDate.plusDays(1).atStartOfDay(CHINA).toInstant();
    }

    /** 建草稿。同一个 Idempotency-Key 重复请求（移动网络重试）返回同一条草稿。 */
    public ReportView createDraft(long userId, byte[] photo, double lng, double lat, Crs crs, Double accuracyM,
                                  Double headingDeg, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 64) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请求头 Idempotency-Key 必填，最长 64 个字符");
        }
        var existing = reports.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), userId, crs);
        }
        LngLat wgs = CoordTransformer.toWgs84(new LngLat(lng, lat), crs);
        StoredMedia stored = media.storeReportPhoto(photo);
        OffsetDateTime now = OffsetDateTime.now(clock);
        Long id;
        try {
            id = tx.execute(status -> {
                long reportId = reports.insertDraft(userId, wgs, accuracyM, headingDeg, idempotencyKey, now);
                reports.insertMedia(reportId, stored, now);
                return reportId;
            });
        } catch (DuplicateKeyException e) {
            // 两个相同 Key 的请求同时到达：输的一方返回赢的那条
            return replay(reports.findByIdempotencyKey(idempotencyKey).orElseThrow(), userId, crs);
        }
        aiProcessor.process(id);
        return view(reports.findById(id).orElseThrow(), crs);
    }

    public ReportView get(long reportId, long viewerId, Crs crs) {
        ReportRepository.ReportRow r = reports.findById(reportId)
                .filter(row -> row.userId() == viewerId || isReviewer())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "上报不存在"));
        return view(r, crs);
    }

    public SubmitResult submit(long reportId, long userId, SubmitRequest req) {
        ReportRepository.ReportRow r = reports.findById(reportId)
                .filter(row -> row.userId() == userId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "上报不存在"));
        switch (r.status()) {
            case "AI_PENDING" -> throw new BizException(ErrorCode.PARAM_INVALID, "AI 还在识别，请稍后再提交");
            case "AI_DONE", "AI_FAILED" -> { }
            default -> throw new BizException(ErrorCode.PARAM_INVALID, "这条上报已经提交过了");
        }
        String typeCode = req.typeCode().trim();
        EventRepository.TypeInfo type = events.findType(typeCode)
                .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID, "未知的障碍类型：" + typeCode));
        int severity = req.severity() == null ? type.defaultSeverity() : req.severity();
        double reliability = reputations.find(userId).reliability();
        Instant now = clock.instant();

        if ("AI_FAILED".equals(r.status())) {
            // AI 识别失败：先进复核队列，审核通过前不参与融合（规划 v1.14）
            List<ReviewReason> reasons = ReviewPolicy.forAiFailed(severity, reliability);
            tx.executeWithoutResult(status -> {
                if (!reports.markInReview(r.id(), typeCode, severity, req.expectedEndDate())) {
                    throw new BizException(ErrorCode.PARAM_INVALID, "这条上报已经提交过了");
                }
                reviews.insertReportTask(r.id(), reasons, now);
            });
            return new SubmitResult(r.id(), "IN_REVIEW", null, reasons);
        }

        double aiProb = r.aiProb() != null ? r.aiProb() : 0.5;
        String aiTypeCode = aiViews.suggestedTypeCode(r.aiResult());
        // 融合、标记已提交、建复核任务在同一个事务里：重复提交时整体回滚，不会融合两次
        return tx.execute(status -> {
            FusionOutcome outcome = fusion.fuseReport(r.id(), userId, new LngLat(r.lng(), r.lat()), r.accuracyM(),
                    typeCode, severity, aiProb, reliability, expectedEndInstant(req.expectedEndDate()));
            if (!reports.markSubmitted(r.id(), outcome.merged(), typeCode, severity, req.expectedEndDate(),
                    outcome.eventId())) {
                throw new BizException(ErrorCode.PARAM_INVALID, "这条上报已经提交过了");
            }
            List<ReviewReason> reasons = outcome.eventStatus().isLive()
                    ? ReviewPolicy.afterFusion(severity, outcome.credibility(), reliability, aiTypeCode, typeCode)
                    : List.of();
            if (!reasons.isEmpty()) {
                reviews.upsertEventTask(r.id(), outcome.eventId(), reasons, now);
            }
            return new SubmitResult(r.id(), outcome.merged() ? "MERGED" : "SUBMITTED", outcome, reasons);
        });
    }

    public PageResult<ReportView> mine(long userId, int page, int size, Crs crs) {
        if (page < 1 || size < 1 || size > 50) {
            throw new BizException(ErrorCode.PARAM_INVALID, "page 从 1 开始，size 取 1–50");
        }
        List<ReportView> records = reports.findByUser(userId, size, (long) (page - 1) * size).stream()
                .map(r -> view(r, crs)).toList();
        return new PageResult<>(records, reports.countByUser(userId));
    }

    private ReportView replay(ReportRepository.ReportRow r, long userId, Crs crs) {
        if (r.userId() != userId) {
            throw new BizException(ErrorCode.IDEMPOTENCY_CONFLICT, "Idempotency-Key 已被使用");
        }
        return view(r, crs);
    }

    private ReportView view(ReportRepository.ReportRow r, Crs crs) {
        LngLat p = CoordTransformer.fromWgs84(new LngLat(r.lng(), r.lat()), crs);
        String photoUrl = r.mediaKey() == null ? null
                : storage.presignGet(storageProperties.rawBucket(), r.mediaKey(), storageProperties.presignTtl()).toString();
        return new ReportView(r.id(), r.status(), p.lng(), p.lat(), crs.name(), r.accuracyM(), aiViews.toView(r.aiResult()),
                r.userTypeCode(), r.userSeverity(), r.reportedEndAt(), r.eventId(), photoUrl, r.createdAt());
    }

    private static boolean isReviewer() {
        return StpUtil.getRoleList().stream().anyMatch(REVIEWER_ROLES::contains);
    }
}
