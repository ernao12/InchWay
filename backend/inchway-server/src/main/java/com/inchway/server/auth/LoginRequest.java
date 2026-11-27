package com.inchway.server.auth;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 账号密码登录请求。 */
@Schema(description = "账号密码登录")
public record LoginRequest(
        @Schema(description = "用户名", example = "public1") @NotBlank(message = "用户名不能为空") @Size(max = 32)
        String username,
        @Schema(description = "密码") @NotBlank(message = "密码不能为空") @Size(max = 72, message = "密码最长 72 个字符")
        String password) {
}
