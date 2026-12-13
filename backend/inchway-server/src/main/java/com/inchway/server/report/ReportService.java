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
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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

    /** 预计结束日期最远能选几天以后（FR-U02；和小程序日期选择器的上限一致）。 */
    static final int MAX_EXPECTED_END_DAYS = 90;

    private static final Set<String> REVIEWER_ROLES = Set.of("SUPER_ADMIN", "OPERATOR", "REVIEWER");

    /** 地图校正最多挪多远（米），再远多半是点错了地方（FR-U03）。 */
    static final double MAX_CORRECTION_M = 200;

    /** 校正后的位置误差（米）：地图上点选的误差，关联半径因此取下限 15 米（规划 §6.1.3：手动校正最可靠）。 */
    static final double MANUAL_ACCURACY_M = 5;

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

    /**
     * 预计结束日期只能选今天到 {@value #MAX_EXPECTED_END_DAYS} 天以内（北京时间，SRS FR-U02）。
     * 客户端的日期选择器已经限制了范围，这里防止绕过客户端直接调接口。
     */
    static void checkExpectedEnd(LocalDate endDate, Instant now) {
        if (endDate == null) {
            return;
        }
        LocalDate today = LocalDate.ofInstant(now, CHINA);
        if (endDate.isBefore(today) || endDate.isAfter(today.plusDays(MAX_EXPECTED_END_DAYS))) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "预计结束日期只能选今天到 " + MAX_EXPECTED_END_DAYS + " 天以内");
        }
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
        return view(reports.findById(id).orElseThrow(), userId, crs);
    }

    public ReportView get(long reportId, long viewerId, Crs crs) {
        return view(findVisible(reportId, viewerId), viewerId, crs);
    }

    /** 查看者能看到的上报：自己的，或者查看者是审核员、运营、超级管理员；看不到时和不存在一样报 404。 */
    ReportRepository.ReportRow findVisible(long reportId, long viewerId) {
        return reports.findById(reportId)
                .filter(row -> row.userId() == viewerId || isReviewer())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "上报不存在"));
    }

    public SubmitResult submit(long reportId, long userId, SubmitRequest req) {
        ReportRepository.ReportRow r = reports.findById(reportId)
                .filter(row -> row.userId() == userId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "上报不存在"));
        switch (r.status()) {
            case "AI_PENDING" -> throw new BizException(ErrorCode.IDEMPOTENCY_CONFLICT, "AI 还在识别，请稍后再提交");
            case "AI_DONE", "AI_FAILED" -> { }
            default -> throw new BizException(ErrorCode.IDEMPOTENCY_CONFLICT, "这条上报已经提交过了");
        }
        String typeCode = req.typeCode().trim();
        EventRepository.TypeInfo type = events.findType(typeCode)
                .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID, "未知的障碍类型：" + typeCode));
        int severity = req.severity() == null ? type.defaultSeverity() : req.severity();
        Instant now = clock.instant();
        checkExpectedEnd(req.expectedEndDate(), now);
        double reliability = reputations.find(userId, now).reliability();
        OffsetDateTime submittedAt = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        // 地图校正（FR-U03）：用户点的位置代替定位点，关联和融合都按校正后的位置算
        LngLat corrected = correctedPoint(r, req);
        LngLat point = corrected != null ? corrected : new LngLat(r.lng(), r.lat());
        Double accuracyM = corrected != null ? MANUAL_ACCURACY_M : r.accuracyM();

        if ("AI_FAILED".equals(r.status())) {
            // AI 识别失败：先进复核队列，审核通过前不参与融合（规划 v1.14）
            List<ReviewReason> reasons = ReviewPolicy.forAiFailed(severity, reliability);
            tx.executeWithoutResult(status -> {
                applyCorrection(r.id(), corrected);
                if (!reports.markInReview(r.id(), typeCode, severity, req.expectedEndDate(), submittedAt)) {
                    throw new BizException(ErrorCode.IDEMPOTENCY_CONFLICT, "这条上报已经提交过了");
                }
                reviews.insertReportTask(r.id(), reasons, now);
            });
            return new SubmitResult(r.id(), "IN_REVIEW", null, reasons);
        }

        double aiProb = r.aiProb() != null ? r.aiProb() : 0.5;
        String aiTypeCode = aiViews.suggestedTypeCode(r.aiResult());
        // 融合、标记已提交、建复核任务在同一个事务里：重复提交时整体回滚，不会融合两次
        return tx.execute(status -> {
            applyCorrection(r.id(), corrected);
            FusionOutcome outcome = fusion.fuseReport(r.id(), userId, point, accuracyM,
                    typeCode, severity, aiProb, reliability, expectedEndInstant(req.expectedEndDate()));
            if (!reports.markSubmitted(r.id(), outcome.merged(), typeCode, severity, req.expectedEndDate(),
                    outcome.eventId(), submittedAt)) {
                throw new BizException(ErrorCode.IDEMPOTENCY_CONFLICT, "这条上报已经提交过了");
            }
            List<ReviewReason> reasons = outcome.eventStatus().isLive()
                    ? ReviewPolicy.afterFusion(severity, outcome.credibility(), reliability, aiTypeCode, typeCode)
                    : List.of();
            if (!reasons.isEmpty()) {
                // 取融合之后的时刻：时间线上先有事件（状态变化记在融合时），再进复核
                reviews.upsertEventTask(r.id(), outcome.eventId(), reasons, clock.instant());
            }
            return new SubmitResult(r.id(), outcome.merged() ? "MERGED" : "SUBMITTED", outcome, reasons);
        });
    }

    /**
     * 校正位置：经纬度要么都给、要么都不给；转成 WGS-84 后离定位点超过 200 米时拒绝。
     * 没校正时返回 null。
     */
    private LngLat correctedPoint(ReportRepository.ReportRow r, SubmitRequest req) {
        if (req.lng() == null && req.lat() == null) {
            return null;
        }
        if (req.lng() == null || req.lat() == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "校正位置要同时给经度和纬度");
        }
        LngLat wgs = CoordTransformer.toWgs84(new LngLat(req.lng(), req.lat()), Crs.parse(req.crs()));
        double moved = reports.distanceM(r.id(), wgs);
        if (moved > MAX_CORRECTION_M) {
            throw new BizException(ErrorCode.PARAM_INVALID, String.format(Locale.ROOT,
                    "校正后的位置离定位点约 %.0f 米，超过 %.0f 米：请确认点对了地方，或回到现场重拍", moved, MAX_CORRECTION_M));
        }
        return wgs;
    }

    /** 写入校正后的位置（没校正时什么也不做）；上报已经提交过（并发重复提交）时抛错，整个事务回滚。 */
    private void applyCorrection(long reportId, LngLat corrected) {
        if (corrected != null && !reports.correctLocation(reportId, corrected, MANUAL_ACCURACY_M)) {
            throw new BizException(ErrorCode.IDEMPOTENCY_CONFLICT, "这条上报已经提交过了");
        }
    }

    public PageResult<ReportView> mine(long userId, int page, int size, Crs crs) {
        if (page < 1 || size < 1 || size > 50) {
            throw new BizException(ErrorCode.PARAM_INVALID, "page 从 1 开始，size 取 1–50");
        }
        List<ReportRepository.ReportRow> rows = reports.findByUser(userId, size, (long) (page - 1) * size);
        Map<Long, Long> detours = reports.detourCounts(rows.stream().map(ReportRepository.ReportRow::id).toList());
        List<ReportView> records = rows.stream()
                .map(r -> view(r, userId, crs, detours.getOrDefault(r.id(), 0L))).toList();
        return new PageResult<>(records, reports.countByUser(userId));
    }

    /** “我的上报”页顶部的汇总：上报条数，和合计帮助路线绕开障碍的次数（FR-U04）。 */
    public MyReportSummary summary(long userId) {
        return new MyReportSummary(reports.countByUser(userId), reports.detourTotal(userId));
    }

    private ReportView replay(ReportRepository.ReportRow r, long userId, Crs crs) {
        if (r.userId() != userId) {
            throw new BizException(ErrorCode.IDEMPOTENCY_CONFLICT, "Idempotency-Key 已被使用");
        }
        return view(r, userId, crs);
    }

    private ReportView view(ReportRepository.ReportRow r, long viewerId, Crs crs) {
        return view(r, viewerId, crs, null);
    }

    private ReportView view(ReportRepository.ReportRow r, long viewerId, Crs crs, Long detourCount) {
        LngLat p = CoordTransformer.fromWgs84(new LngLat(r.lng(), r.lat()), crs);
        return new ReportView(r.id(), r.status(), p.lng(), p.lat(), crs.name(), r.accuracyM(), r.locSource(),
                aiViews.toView(r.aiResult()),
                r.userTypeCode(), r.userSeverity(), r.reportedEndAt(), r.eventId(), photoUrl(r, viewerId),
                r.createdAt(), detourCount);
    }

    /**
     * 照片链接：本人看自己拍的原图；审核员等非本人只给打码图，没有打码图时为空。
     * 原图要在复核工作台申请，每次记审计（FR-S02），这里不能绕过去。
     */
    private String photoUrl(ReportRepository.ReportRow r, long viewerId) {
        boolean own = r.userId() == viewerId;
        String key = own ? r.mediaKey() : r.mediaPublicKey();
        if (key == null) {
            return null;
        }
        String bucket = own ? storageProperties.rawBucket() : storageProperties.publicBucket();
        return storage.presignGet(bucket, key, storageProperties.presignTtl()).toString();
    }

    private static boolean isReviewer() {
        return StpUtil.getRoleList().stream().anyMatch(REVIEWER_ROLES::contains);
    }
}
