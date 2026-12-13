package com.inchway.server.volunteer;

import cn.dev33.satoken.stp.StpUtil;
import com.inchway.common.api.ApiResponse;
import com.inchway.common.api.PageResult;
import com.inchway.server.user.UserEntity;
import com.inchway.server.user.UserService;
import com.inchway.server.volunteer.VolunteerDtos.AdminView;
import com.inchway.server.volunteer.VolunteerDtos.ApplicationView;
import com.inchway.server.volunteer.VolunteerDtos.ApplyRequest;
import com.inchway.server.volunteer.VolunteerDtos.ReviewRequest;
import com.inchway.server.volunteer.VolunteerDtos.Status;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 志愿者申请（小程序）与审核（管理端，FR-W10）。 */
@RestController
@Tag(name = "志愿者", description = "申请成为志愿者；管理端审核、驳回、停用")
public class VolunteerController {

    private final VolunteerService volunteers;
    private final UserService users;

    public VolunteerController(VolunteerService volunteers, UserService users) {
        this.volunteers = volunteers;
        this.users = users;
    }

    @GetMapping("/api/v1/volunteers/me/application")
    @Operation(summary = "我的志愿者申请", description = "没有申请过时 data 为 null")
    public ApiResponse<ApplicationView> myApplication() {
        return ApiResponse.ok(volunteers.myApplication(StpUtil.getLoginIdAsLong()).orElse(null),
                TraceIdFilter.current());
    }

    @PostMapping("/api/v1/volunteers/me/application")
    @Operation(summary = "申请成为志愿者",
            description = "公众账号可申请；审核中可以修改，被驳回后可以重新申请。审核通过后账号角色改为志愿者")
    public ApiResponse<ApplicationView> apply(@Valid @RequestBody ApplyRequest request) {
        return ApiResponse.ok(volunteers.apply(actor(), request), TraceIdFilter.current());
    }

    @GetMapping("/api/v1/admin/volunteers")
    @Operation(summary = "志愿者申请列表", description = "运营和超级管理员；按申请时间倒序")
    public ApiResponse<PageResult<AdminView>> list(
            @Parameter(description = "按状态筛选") @RequestParam(required = false) Status status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(volunteers.list(actor(), status, page, size), TraceIdFilter.current());
    }

    @PostMapping("/api/v1/admin/volunteers/{userId}/approve")
    @Operation(summary = "通过", description = "待审核或已停用 → 已通过，账号角色改为志愿者；记审计日志")
    public ApiResponse<AdminView> approve(@PathVariable long userId, HttpServletRequest http) {
        return ApiResponse.ok(volunteers.approve(actor(), userId, http.getRemoteAddr()), TraceIdFilter.current());
    }

    @PostMapping("/api/v1/admin/volunteers/{userId}/reject")
    @Operation(summary = "驳回", description = "待审核 → 已驳回，必须写原因；记审计日志")
    public ApiResponse<AdminView> reject(@PathVariable long userId, @Valid @RequestBody ReviewRequest request,
                                         HttpServletRequest http) {
        return ApiResponse.ok(volunteers.reject(actor(), userId, request.comment(), http.getRemoteAddr()),
                TraceIdFilter.current());
    }

    @PostMapping("/api/v1/admin/volunteers/{userId}/suspend")
    @Operation(summary = "停用", description = "已通过 → 已停用，角色改回公众并强制下线；正在服务中的不能停用；记审计日志")
    public ApiResponse<AdminView> suspend(@PathVariable long userId, @Valid @RequestBody ReviewRequest request,
                                          HttpServletRequest http) {
        return ApiResponse.ok(volunteers.suspend(actor(), userId, request.comment(), http.getRemoteAddr()),
                TraceIdFilter.current());
    }

    private VolunteerService.Actor actor() {
        UserEntity u = users.get(StpUtil.getLoginIdAsLong());
        return new VolunteerService.Actor(u.getId(), u.getRole());
    }
}
