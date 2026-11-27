package com.inchway.server.user;

import com.inchway.common.api.ApiResponse;
import com.inchway.common.api.PageResult;
import com.inchway.server.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 管理端：用户列表（FR-W01）。/api/v1/admin/** 只允许管理端角色访问（SaTokenConfig）。 */
@RestController
@RequestMapping("/api/v1/admin/users")
@Tag(name = "用户管理", description = "管理端的用户与角色（FR-W01）")
public class AdminUserController {

    private final UserService users;

    public AdminUserController(UserService users) {
        this.users = users;
    }

    @GetMapping
    @Operation(summary = "分页列出用户", description = "需要管理端角色")
    public ApiResponse<PageResult<UserView>> list(@RequestParam(defaultValue = "1") int page,
                                                  @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(users.page(page, size), TraceIdFilter.current());
    }
}
