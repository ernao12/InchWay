package com.inchway.server.user;

import cn.dev33.satoken.stp.StpUtil;
import com.inchway.common.api.ApiResponse;
import com.inchway.common.api.PageResult;
import com.inchway.server.user.AdminUserService.AdminUserView;
import com.inchway.server.user.AdminUserService.ChangeRoleRequest;
import com.inchway.server.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 管理端：用户与角色（FR-W01，规划 §7.3 /system/users 简版）。 */
@RestController
@RequestMapping("/api/v1/admin/users")
@Tag(name = "用户管理", description = "管理端的用户与角色（FR-W01）")
public class AdminUserController {

    private final AdminUserService admin;
    private final UserService users;

    public AdminUserController(AdminUserService admin, UserService users) {
        this.admin = admin;
        this.users = users;
    }

    @GetMapping
    @Operation(summary = "分页列出用户", description = "运营和超级管理员；按角色、用户名或显示名筛选")
    public ApiResponse<PageResult<AdminUserView>> list(
            @Parameter(description = "按角色筛选") @RequestParam(required = false) Role role,
            @Parameter(description = "用户名或显示名包含") @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(admin.page(actor(), role, keyword, page, size), TraceIdFilter.current());
    }

    @PutMapping("/{id}/role")
    @Operation(summary = "改角色", description = "超级管理员；不能改自己；处置单位要选组织；记审计日志")
    public ApiResponse<Void> changeRole(@PathVariable long id, @Valid @RequestBody ChangeRoleRequest request,
                                        HttpServletRequest http) {
        admin.changeRole(actor(), id, request, http.getRemoteAddr());
        return ApiResponse.ok(null, TraceIdFilter.current());
    }

    @PostMapping("/{id}/disable")
    @Operation(summary = "停用账号", description = "超级管理员；登录被拒，已登录的会话踢下线；记审计日志")
    public ApiResponse<Void> disable(@PathVariable long id, HttpServletRequest http) {
        admin.disable(actor(), id, http.getRemoteAddr());
        return ApiResponse.ok(null, TraceIdFilter.current());
    }

    @PostMapping("/{id}/enable")
    @Operation(summary = "启用账号", description = "超级管理员；记审计日志")
    public ApiResponse<Void> enable(@PathVariable long id, HttpServletRequest http) {
        admin.enable(actor(), id, http.getRemoteAddr());
        return ApiResponse.ok(null, TraceIdFilter.current());
    }

    private AdminUserService.Actor actor() {
        UserEntity u = users.get(StpUtil.getLoginIdAsLong());
        return new AdminUserService.Actor(u.getId(), u.getRole());
    }
}
