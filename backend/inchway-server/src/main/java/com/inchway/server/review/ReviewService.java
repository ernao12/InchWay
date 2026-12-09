package com.inchway.server.review;

import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.api.PageResult;
import com.inchway.common.geo.CoordTransformer;
import com.inchway.common.geo.Crs;
import com.inchway.common.geo.LngLat;
import com.inchway.fusion.FusionParams;
import com.inchway.fusion.Reputation;
import com.inchway.server.media.ObjectStorage;
import com.inchway.server.media.StorageProperties;
import com.inchway.server.obstacle.EventRepository;
import com.inchway.server.obstacle.FusionOutcome;
import com.inchway.server.obstacle.FusionService;
import com.inchway.server.obstacle.ReputationRepository;
import com.inchway.server.report.AiViewMapper;
import com.inchway.server.report.ReportRepository;
import com.inchway.server.report.ReportService;
import com.inchway.server.system.ObstacleTypeRepository;
import com.inchway.server.system.ObstacleTypeView;
import com.inchway.server.user.UserService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 人工复核（FR-W03）。复核结论按规划 §6.2.2 作为证据融合：通过 ℓ ← max(ℓ, logit 0.95)，驳回 ℓ ← min(ℓ, logit 0.05)；
 * 并按 §6.2.5 回写上报者信誉：通过 α + 1，驳回 β + 2。AI 识别失败的上报审核通过后才融合（规划 v1.14）。
 */
@Service
public class ReviewService {

    /** 队列最多扫描这么多条待复核任务，在内存里按优先级排序（课程项目规模足够）。 */
    static final int QUEUE_SCAN_LIMIT = 500;
    /** 候选事件的搜索半径（米）。 */
    static final double CANDIDATE_RADIUS_M = 50;
    static final int CANDIDATE_LIMIT = 5;
    /** pHash 汉明距离 ≤ 8 视为相似图片（§6.2.1）。 */
    static final int SIMILAR_MAX_DISTANCE = 8;
    static final int SIMILAR_LIMIT = 5;
    static final String NOTE_EVENT_ENDED = "事件已经结束，只记录了审核结论";

    private final ReviewRepository reviews;
    private final ReportRepository reports;
    private final EventRepository events;
    private final FusionService fusion;
    private final ReputationRepository reputations;
    private final UserService users;
    private final ObstacleTypeRepository types;
    private final AiViewMapper aiViews;
    private final ObjectStorage storage;
    private final StorageProperties storageProperties;
    private final FusionParams params;
    private final TransactionTemplate tx;
    private final Clock clock;

    public ReviewService(ReviewRepository reviews, ReportRepository reports, EventRepository events,
                         FusionService fusion, ReputationRepository reputations, UserService users,
                         ObstacleTypeRepository types, AiViewMapper aiViews, ObjectStorage storage,
                         StorageProperties storageProperties, FusionParams params, TransactionTemplate tx,
                         Clock clock) {
        this.reviews = reviews;
        this.reports = reports;
        this.events = events;
        this.fusion = fusion;
        this.reputations = reputations;
        this.users = users;
        this.types = types;
        this.aiViews = aiViews;
        this.storage = storage;
        this.storageProperties = storageProperties;
        this.params = params;
        this.tx = tx;
        this.clock = clock;
    }

    /** 待复核队列，按优先级由高到低。 */
    public PageResult<ReviewTaskSummary> queue(int page, int size) {
        if (page < 1 || size < 1 || size > 100) {
            throw new BizException(ErrorCode.PARAM_INVALID, "page 从 1 开始，size 取 1–100");
        }
        Instant now = clock.instant();
        List<ReviewTaskSummary> all = reviews.findOpen(now, halfLifeAfterEndHours(), QUEUE_SCAN_LIMIT).stream()
                .map(t -> summary(t, now))
                .sorted(Comparator.comparingDouble(ReviewTaskSummary::priority).reversed()
                        .thenComparing(ReviewTaskSummary::createdAt))
                .toList();
        int from = Math.min((page - 1) * size, all.size());
        int to = Math.min(from + size, all.size());
        return new PageResult<>(all.subList(from, to), all.size());
    }

    public ReviewTaskDetail detail(long id, Crs crs) {
        Instant now = clock.instant();
        ReviewRepository.TaskRow t = reviews.find(id, now, halfLifeAfterEndHours())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "复核任务不存在"));
        ReportRepository.ReportRow r = reports.findById(t.reportId()).orElseThrow();
        Map<String, String> typeNames = typeNames();
        LngLat reportPoint = new LngLat(r.lng(), r.lat());
        LngLat rp = CoordTransformer.fromWgs84(reportPoint, crs);
        String redactedUrl = r.mediaPublicKey() == null ? null
                : storage.presignGet(storageProperties.publicBucket(), r.mediaPublicKey(),
                        storageProperties.presignTtl()).toString();
        var report = new ReviewTaskDetail.ReviewReport(r.id(), r.status(), rp.lng(), rp.lat(), crs.name(),
                r.accuracyM(), r.locSource(), r.createdAt(), r.userTypeCode(),
                r.userTypeCode() == null ? null : typeNames.get(r.userTypeCode()), r.userSeverity(),
                r.reportedEndAt(), aiViews.toView(r.aiResult()), redactedUrl);

        ReviewRepository.ReporterHistory history = reviews.reporterHistory(r.userId());
        var reporter = new ReviewTaskDetail.ReviewReporter(r.userId(), users.get(r.userId()).getDisplayName(),
                reputations.find(r.userId(), now).reliability(), reports.countByUser(r.userId()), history.approved(),
                history.rejected());

        ReviewTaskDetail.ReviewEvent event = t.eventId() == null ? null
                : events.findById(t.eventId()).map(e -> {
                    LngLat ep = CoordTransformer.fromWgs84(new LngLat(e.lng(), e.lat()), crs);
                    return new ReviewTaskDetail.ReviewEvent(e.id(), e.typeCode(), typeNames.get(e.typeCode()),
                            e.category(), e.severity(), e.status(), t.credibility() == null ? 0 : t.credibility(),
                            e.reporterCount(), e.recurrenceCount(), ep.lng(), ep.lat(), odt(e.firstSeenAt()),
                            odt(e.lastEvidenceAt()));
                }).orElse(null);

        List<ReviewTaskDetail.ReviewCandidate> candidates = reviews.candidates(reportPoint, t.eventId(),
                        CANDIDATE_RADIUS_M, now, halfLifeAfterEndHours(), CANDIDATE_LIMIT).stream()
                .map(c -> {
                    LngLat cp = CoordTransformer.fromWgs84(new LngLat(c.lng(), c.lat()), crs);
                    return new ReviewTaskDetail.ReviewCandidate(c.id(), c.typeCode(), c.typeName(), c.status(),
                            c.credibility(), c.distanceM(), cp.lng(), cp.lat());
                })
                .toList();
        List<ReviewTaskDetail.ReviewSimilarPhoto> similar = r.phash() == null ? List.of()
                : reviews.similarPhotos(r.id(), r.phash(), r.userId(), SIMILAR_MAX_DISTANCE, SIMILAR_LIMIT).stream()
                        .map(s -> new ReviewTaskDetail.ReviewSimilarPhoto(s.reportId(), s.sameUser(),
                                s.hammingDistance(), s.createdAt()))
                        .toList();
        return new ReviewTaskDetail(t.id(), t.targetType(), t.reasons(), t.status(), t.decision(),
                priority(t, now), t.createdAt(), report, reporter, event, candidates, similar);
    }

    /** 提交复核结论；整个处理在一个事务里：锁任务 → 融合 → 改上报状态 → 回写信誉 → 关闭任务。 */
    public DecisionResult decide(long id, long reviewerId, DecisionRequest req) {
        if (req.decision() == ReviewDecision.MERGE && req.mergeIntoEventId() == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "合并时要指定合并进哪个事件");
        }
        String typeCode = req.typeCode() == null || req.typeCode().isBlank() ? null : req.typeCode().trim();
        return tx.execute(status -> {
            Instant now = clock.instant();
            ReviewRepository.TaskRow t = reviews.findForUpdate(id, now, halfLifeAfterEndHours())
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "复核任务不存在"));
            if (!"OPEN".equals(t.status())) {
                throw new BizException(ErrorCode.IDEMPOTENCY_CONFLICT, "这条复核已经处理过了");
            }
            boolean reportTarget = "REPORT".equals(t.targetType());
            if (req.decision() == ReviewDecision.MERGE && !reportTarget) {
                throw new BizException(ErrorCode.PARAM_INVALID, "已融合的事件暂不支持合并，请选择通过或驳回");
            }
            ReportRepository.ReportRow r = reports.findById(t.reportId()).orElseThrow();
            return req.decision() == ReviewDecision.REJECT
                    ? reject(t, r, reviewerId, now, reportTarget)
                    : approve(t, r, req, typeCode, reviewerId, now, reportTarget);
        });
    }

    /** 申请看原图：返回临时链接，并记一条审计（规划 §7.3）。 */
    public OriginalPhotoView originalPhoto(long id, long reviewerId, String clientIp) {
        Instant now = clock.instant();
        ReviewRepository.TaskRow t = reviews.find(id, now, halfLifeAfterEndHours())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "复核任务不存在"));
        ReportRepository.ReportRow r = reports.findById(t.reportId()).orElseThrow();
        if (r.mediaKey() == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "这条上报没有照片");
        }
        reviews.audit(reviewerId, "VIEW_ORIGINAL_PHOTO", "REPORT", r.id(), clientIp, now);
        Duration ttl = storageProperties.presignTtl();
        String url = storage.presignGet(storageProperties.rawBucket(), r.mediaKey(), ttl).toString();
        return new OriginalPhotoView(url, ttl.toSeconds());
    }

    private DecisionResult approve(ReviewRepository.TaskRow t, ReportRepository.ReportRow r, DecisionRequest req,
                                   String typeCode, long reviewerId, Instant now, boolean reportTarget) {
        String decidedType = typeCode != null ? typeCode : t.typeCode();
        int decidedSeverity = req.severity() != null ? req.severity() : t.severity();
        String reportStatus = r.status();
        Long eventId = t.eventId();
        String eventStatus = t.eventStatus();
        Double credibility = t.credibility();
        String note = null;
        if (reportTarget) {
            Long mergeInto = req.decision() == ReviewDecision.MERGE ? req.mergeIntoEventId() : null;
            FusionOutcome o = fusion.fuseApprovedReport(r.id(), r.userId(), new LngLat(r.lng(), r.lat()),
                    r.accuracyM(), decidedType, decidedSeverity, reputations.find(r.userId(), now).reliability(),
                    ReportService.expectedEndInstant(r.reportedEndAt()), mergeInto);
            if (!reports.markReviewedIntoEvent(r.id(), o.merged(), o.eventId())) {
                throw new BizException(ErrorCode.IDEMPOTENCY_CONFLICT, "上报状态已经变了，请刷新后重试");
            }
            reportStatus = o.merged() ? "MERGED" : "SUBMITTED";
            eventId = o.eventId();
            eventStatus = o.eventStatus().name();
            credibility = o.credibility();
            if (o.merged()) {
                penalizeRefutedDenials(o.eventId(), r.createdAt().toInstant(), now);
            }
        } else {
            Optional<FusionOutcome> o = fusion.applyReview(t.eventId(), r.id(), true, typeCode, req.severity());
            if (o.isPresent()) {
                eventStatus = o.get().eventStatus().name();
                credibility = o.get().credibility();
                penalizeRefutedDenials(t.eventId(), r.createdAt().toInstant(), now);
            } else {
                note = NOTE_EVENT_ENDED;
            }
        }
        Reputation rep = reputations.recordConfirmed(r.userId(), now);
        reviews.close(t.id(), req.decision(), decidedType, decidedSeverity, eventId, reviewerId, now, note);
        return new DecisionResult(t.id(), req.decision(), reportStatus, eventId, eventStatus, credibility,
                rep.reliability(), note);
    }

    /**
     * 否认被证实（§6.2.5）：复核确认了照片里的障碍，拍照前一个半衰期内对这个事件说过“没了”的用户各 β + 1；
     * 永久类型不会自己消失，复核之前的否认都算。拍照之后的否认不追究：会衰减的障碍拍照后可能真的没了。
     * 上一次复核通过之前的否认已经算过，不重复（见 {@link ReputationRepository#recordDenialsRefuted}）。
     *
     * @param photoAt 被复核的上报建草稿（拍照上传）的时刻
     */
    private void penalizeRefutedDenials(long eventId, Instant photoAt, Instant now) {
        Duration halfLife = events.findById(eventId).map(row -> row.typeParams().halfLife()).orElse(null);
        if (halfLife == null) {
            reputations.recordDenialsRefuted(eventId, Instant.EPOCH, now, now);
        } else {
            reputations.recordDenialsRefuted(eventId, photoAt.minus(halfLife), photoAt, now);
        }
    }

    private DecisionResult reject(ReviewRepository.TaskRow t, ReportRepository.ReportRow r, long reviewerId,
                                  Instant now, boolean reportTarget) {
        String eventStatus = t.eventStatus();
        Double credibility = t.credibility();
        String note = null;
        if (!reportTarget) {
            Optional<FusionOutcome> o = fusion.applyReview(t.eventId(), r.id(), false, null, null);
            if (o.isPresent()) {
                eventStatus = o.get().eventStatus().name();
                credibility = o.get().credibility();
            } else {
                note = NOTE_EVENT_ENDED;
            }
        }
        if (!reports.markRejected(r.id())) {
            throw new BizException(ErrorCode.IDEMPOTENCY_CONFLICT, "上报状态已经变了，请刷新后重试");
        }
        Reputation rep = reputations.recordRejected(r.userId(), now);
        reviews.close(t.id(), ReviewDecision.REJECT, null, null, t.eventId(), reviewerId, now, note);
        return new DecisionResult(t.id(), ReviewDecision.REJECT, "REJECTED", t.eventId(), eventStatus, credibility,
                rep.reliability(), note);
    }

    private ReviewTaskSummary summary(ReviewRepository.TaskRow t, Instant now) {
        long waitingMinutes = Math.max(0, Duration.between(t.createdAt().toInstant(), now).toMinutes());
        return new ReviewTaskSummary(t.id(), t.targetType(), t.reasons(), priority(t, now), waitingMinutes,
                t.reportId(), t.typeCode(), t.typeName(), t.severity(), t.eventId(), t.eventStatus(),
                t.credibility(), t.createdAt());
    }

    private static double priority(ReviewRepository.TaskRow t, Instant now) {
        return ReviewPolicy.priority(t.severity(), t.credibility(), Duration.between(t.createdAt().toInstant(), now));
    }

    private Map<String, String> typeNames() {
        return types.findAll().stream().collect(Collectors.toMap(ObstacleTypeView::code, ObstacleTypeView::name));
    }

    private double halfLifeAfterEndHours() {
        return params.halfLifeAfterEnd().toSeconds() / 3600.0;
    }

    private static OffsetDateTime odt(Instant i) {
        return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
