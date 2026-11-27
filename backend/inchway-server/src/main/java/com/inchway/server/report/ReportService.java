package com.inchway.server.report;

import cn.dev33.satoken.stp.StpUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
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
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;
    private final Clock clock;

    public ReportService(ReportRepository reports, MediaService media, ObjectStorage storage,
                         StorageProperties storageProperties, ReportAiProcessor aiProcessor, FusionService fusion,
                         EventRepository events, ReputationRepository reputations, TransactionTemplate tx,
                         ObjectMapper mapper, Clock clock) {
        this.reports = reports;
        this.media = media;
        this.storage = storage;
        this.storageProperties = storageProperties;
        this.aiProcessor = aiProcessor;
        this.fusion = fusion;
        this.events = events;
        this.reputations = reputations;
        this.tx = tx;
        this.mapper = mapper;
        this.clock = clock;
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
            case "SUBMITTED", "MERGED" -> throw new BizException(ErrorCode.PARAM_INVALID, "这条上报已经提交过了");
            default -> { }
        }
        String typeCode = req.typeCode().trim();
        EventRepository.TypeInfo type = events.findType(typeCode)
                .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID, "未知的障碍类型：" + typeCode));
        int severity = req.severity() == null ? type.defaultSeverity() : req.severity();
        // 识别失败时暂按 0.5（不加分也不减分）融合；新用户单独上报会因此立即失效。
        // W3 改为：AI_FAILED 的上报先进复核队列，审核通过前不参与融合（规划 v1.14，负责人 2026-11-26 决定）
        double aiProb = "AI_DONE".equals(r.status()) && r.aiProb() != null ? r.aiProb() : 0.5;
        double reliability = reputations.find(userId).reliability();
        Instant expectedEnd = req.expectedEndDate() == null ? null
                : req.expectedEndDate().plusDays(1).atStartOfDay(CHINA).toInstant();
        FusionOutcome outcome = fusion.fuseReport(r.id(), userId, new LngLat(r.lng(), r.lat()), r.accuracyM(),
                typeCode, severity, aiProb, reliability, expectedEnd);
        if (!reports.markSubmitted(r.id(), outcome.merged(), typeCode, severity, req.expectedEndDate(), outcome.eventId())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "这条上报已经提交过了");
        }
        return new SubmitResult(r.id(), outcome);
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
        return new ReportView(r.id(), r.status(), p.lng(), p.lat(), crs.name(), r.accuracyM(), aiView(r),
                r.userTypeCode(), r.userSeverity(), r.reportedEndAt(), r.eventId(), photoUrl, r.createdAt());
    }

    private ReportView.AiView aiView(ReportRepository.ReportRow r) {
        if (r.aiResult() == null) {
            return null;
        }
        try {
            JsonNode n = mapper.readTree(r.aiResult());
            if (n.path("failed").asBoolean(false)) {
                return new ReportView.AiView(true, null, null, null, null, null, null, null);
            }
            return new ReportView.AiView(false, n.path("obstaclePresent").asBoolean(),
                    n.path("obstacleProb").asDouble(), n.path("typeCode").asText(null), n.path("severity").asInt(),
                    n.path("description").asText(null), n.path("provider").asText(null), n.path("model").asText(null));
        } catch (IOException e) {
            return new ReportView.AiView(true, null, null, null, null, null, null, null);
        }
    }

    private static boolean isReviewer() {
        return StpUtil.getRoleList().stream().anyMatch(REVIEWER_ROLES::contains);
    }

}
