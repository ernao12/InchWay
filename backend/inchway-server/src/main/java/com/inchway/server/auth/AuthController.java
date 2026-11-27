package com.inchway.server.auth;

import cn.dev33.satoken.stp.StpUtil;
import com.inchway.common.api.ApiResponse;
import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.server.user.UserEntity;
import com.inchway.server.user.UserService;
import com.inchway.server.user.UserView;
import com.inchway.server.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 认证（规划 §4.6）。微信登录 {@code POST /auth/wx-login} 等拿到 AppSecret 后再做。 */
@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "认证", description = "登录、注销、当前用户")
public class AuthController {

    private final UserService users;
    private final PasswordEncoder passwordEncoder;
    /** 用户名不存在时也做一次哈希校验，让响应时间和密码错误时一样，避免被用来探测用户名。 */
    private final String dummyHash;

    public AuthController(UserService users, PasswordEncoder passwordEncoder) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.dummyHash = passwordEncoder.encode("inchway-dummy");
    }

    @PostMapping("/login")
    @Operation(summary = "账号密码登录", description = "演示账号见 backend/README.md；失败时不区分“用户不存在”和“密码错误”")
    public ApiResponse<LoginResult> login(@Valid @RequestBody LoginRequest request) {
        UserEntity u = users.findByUsername(request.username()).orElse(null);
        boolean hasPassword = u != null && u.getPasswordHash() != null;
        boolean passwordOk = passwordEncoder.matches(request.password(), hasPassword ? u.getPasswordHash() : dummyHash);
        if (!hasPassword || !passwordOk) {
            throw new BizException(ErrorCode.LOGIN_FAILED);
        }
        if (!u.isActive()) {
            throw new BizException(ErrorCode.ACCOUNT_DISABLED);
        }
        StpUtil.login(u.getId());
        users.markLogin(u.getId());
        LoginResult result = new LoginResult(StpUtil.getTokenValue(), "Bearer", StpUtil.getTokenTimeout(), UserView.of(u));
        return ApiResponse.ok(result, TraceIdFilter.current());
    }

    @PostMapping("/logout")
    @Operation(summary = "注销当前令牌")
    public ApiResponse<Void> logout() {
        StpUtil.logout();
        return ApiResponse.ok(null, TraceIdFilter.current());
    }

    @GetMapping("/me")
    @Operation(summary = "当前登录用户")
    public ApiResponse<UserView> me() {
        return ApiResponse.ok(UserView.of(users.get(StpUtil.getLoginIdAsLong())), TraceIdFilter.current());
    }
}
