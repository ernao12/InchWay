package com.inchway.server.review;

import cn.dev33.satoken.stp.StpUtil;
import com.inchway.common.api.ApiResponse;
import com.inchway.common.api.PageResult;
import com.inchway.common.geo.Crs;
import com.inchway.server.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 人工复核（FR-W03，规划 §4.6）。/api/v1/admin/** 本身只允许管理端角色；复核再收窄到审核员、运营、超级管理员，
 * 处置单位账号不能复核。
 */
@RestController
@RequestMapping("/api/v1/admin/review-tasks")
@Tag(name = "人工复核", description = "AI 初筛后的人工复核：队列、详情、结论、看原图")
public class ReviewController {

    private static final String[] REVIEW_ROLES = {"SUPER_ADMIN", "OPERATOR", "REVIEWER"};

    private final ReviewService reviews;

    public ReviewController(ReviewService reviews) {
        this.reviews = reviews;
    }

    @GetMapping
    @Operation(summary = "待复核队列", description = "按优先级（严重度 × 不确定性 × 等待时长）由高到低")
    public ApiResponse<PageResult<ReviewTaskSummary>> queue(@RequestParam(defaultValue = "1") int page,
                                                            @RequestParam(defaultValue = "20") int size) {
        StpUtil.checkRoleOr(REVIEW_ROLES);
        return ApiResponse.ok(reviews.queue(page, size), TraceIdFilter.current());
    }

    @GetMapping("/{id}")
    @Operation(summary = "复核任务详情", description = "照片默认给打码版；原图另外申请（会记审计）")
    public ApiResponse<ReviewTaskDetail> detail(
            @PathVariable long id,
            @Parameter(description = "坐标系：GCJ02（默认）或 WGS84") @RequestParam(required = false) String crs) {
        StpUtil.checkRoleOr(REVIEW_ROLES);
        return ApiResponse.ok(reviews.detail(id, Crs.parse(crs)), TraceIdFilter.current());
    }

    @PostMapping("/{id}/decision")
    @Operation(summary = "提交复核结论", description = "通过、驳回、合并；改类型、改严重度随“通过”一起提交。同一任务只能处理一次")
    public ApiResponse<DecisionResult> decide(@PathVariable long id, @Valid @RequestBody DecisionRequest request) {
        StpUtil.checkRoleOr(REVIEW_ROLES);
        return ApiResponse.ok(reviews.decide(id, StpUtil.getLoginIdAsLong(), request), TraceIdFilter.current());
    }

    @GetMapping("/{id}/original-photo")
    @Operation(summary = "申请查看原图", description = "返回原图的临时链接，每次申请都记一条审计")
    public ApiResponse<OriginalPhotoView> originalPhoto(@PathVariable long id, HttpServletRequest request) {
        StpUtil.checkRoleOr(REVIEW_ROLES);
        // 本地开发没有反向代理，直接取连接地址；上云加 Nginx 后再按 X-Forwarded-For 取（W4 部署时处理）
        return ApiResponse.ok(reviews.originalPhoto(id, StpUtil.getLoginIdAsLong(), request.getRemoteAddr()),
                TraceIdFilter.current());
    }
}
