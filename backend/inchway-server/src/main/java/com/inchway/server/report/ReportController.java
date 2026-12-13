package com.inchway.server.report;

import cn.dev33.satoken.stp.StpUtil;
import com.inchway.common.api.ApiResponse;
import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.api.PageResult;
import com.inchway.common.geo.Crs;
import com.inchway.server.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.io.IOException;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 随手拍上报（FR-U02、FR-U04，规划 §4.6）。 */
@RestController
@RequestMapping("/api/v1/reports")
@Tag(name = "随手拍上报", description = "拍照建草稿 → AI 识别 → 确认后提交 → 融合进事件")
public class ReportController {

    private final ReportService reports;
    private final ReportTimelineService timelines;

    public ReportController(ReportService reports, ReportTimelineService timelines) {
        this.reports = reports;
        this.timelines = timelines;
    }

    @PostMapping(value = "/drafts", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "上传照片和位置，创建草稿并触发 AI 识别",
            description = "必须带请求头 Idempotency-Key；同一个 Key 重复请求返回同一条草稿。识别在后台进行，轮询 GET /reports/{id} 取结果")
    public ApiResponse<ReportView> createDraft(
            @Parameter(description = "照片（JPEG 或 PNG，最大 10 MB）") @RequestPart("photo") MultipartFile photo,
            @Parameter(description = "经度") @RequestParam double lng,
            @Parameter(description = "纬度") @RequestParam double lat,
            @Parameter(description = "坐标系：GCJ02（默认）或 WGS84") @RequestParam(required = false) String crs,
            @Parameter(description = "定位精度（米）") @RequestParam(required = false) Double accuracy,
            @Parameter(description = "拍摄朝向（度）") @RequestParam(required = false) Double heading,
            @RequestHeader("Idempotency-Key") String idempotencyKey) {
        byte[] bytes;
        try {
            bytes = photo.getBytes();
        } catch (IOException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "照片读取失败", e);
        }
        ReportView v = reports.createDraft(StpUtil.getLoginIdAsLong(), bytes, lng, lat, Crs.parse(crs), accuracy,
                heading, idempotencyKey.trim());
        return ApiResponse.ok(v, TraceIdFilter.current());
    }

    @GetMapping("/{id}")
    @Operation(summary = "查询草稿与 AI 结果（客户端轮询）",
            description = "只能看自己的上报；审核员、运营、超级管理员可以看全部，但照片只给打码图（原图在复核工作台申请，记审计）")
    public ApiResponse<ReportView> get(@PathVariable long id, @RequestParam(required = false) String crs) {
        return ApiResponse.ok(reports.get(id, StpUtil.getLoginIdAsLong(), Crs.parse(crs)), TraceIdFilter.current());
    }

    @PostMapping("/{id}/submit")
    @Operation(summary = "确认或修正后提交，进入融合", description = "AI 识别完成（成功或失败）后才能提交，识别中提交返回 409；只能提交一次，重复提交返回 409")
    public ApiResponse<SubmitResult> submit(@PathVariable long id, @Valid @RequestBody SubmitRequest request) {
        return ApiResponse.ok(reports.submit(id, StpUtil.getLoginIdAsLong(), request), TraceIdFilter.current());
    }

    @GetMapping("/mine")
    @Operation(summary = "我的上报（按时间倒序）", description = "每条带 detourCount：帮助路线绕开障碍的次数（FR-U04）")
    public ApiResponse<PageResult<ReportView>> mine(@RequestParam(defaultValue = "1") int page,
                                                    @RequestParam(defaultValue = "20") int size,
                                                    @RequestParam(required = false) String crs) {
        return ApiResponse.ok(reports.mine(StpUtil.getLoginIdAsLong(), page, size, Crs.parse(crs)),
                TraceIdFilter.current());
    }

    @GetMapping("/mine/summary")
    @Operation(summary = "我的上报汇总：上报条数和合计帮助路线绕开障碍的次数（FR-U04）",
            description = "绕行次数：上报融合进的事件在提交之后，出现在别人规划路线的“不考虑障碍时的路线”上、"
                    + "实际路线避开了它的次数。同一个人在同一个整点小时内对同一处障碍只算一次；自己规划路线不算；被驳回的上报不算")
    public ApiResponse<MyReportSummary> mineSummary() {
        return ApiResponse.ok(reports.summary(StpUtil.getLoginIdAsLong()), TraceIdFilter.current());
    }

    @GetMapping("/{id}/timeline")
    @Operation(summary = "上报的状态时间线（FR-U04）",
            description = "上传 → AI 初筛 → 提交 → 人工复核 → 事件生效或失效 → 派单 → 整改 → 办结，按时间先后。"
                    + "只能看自己的上报；审核员、运营、超级管理员可以看全部。不含审核员和处置人员的身份、处理说明")
    public ApiResponse<ReportTimelineView> timeline(@PathVariable long id) {
        return ApiResponse.ok(timelines.timeline(id, StpUtil.getLoginIdAsLong()), TraceIdFilter.current());
    }
}
