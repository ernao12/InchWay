package com.inchway.server.auth;

import com.inchway.server.user.UserView;
import io.swagger.v3.oas.annotations.media.Schema;

/** 登录结果：之后的请求带请求头 {@code Authorization: Bearer <token>}（规划 §4.6）。 */
@Schema(description = "登录结果")
public record LoginResult(
        @Schema(description = "令牌") String token,
        @Schema(description = "令牌类型，固定为 Bearer", example = "Bearer") String tokenType,
        @Schema(description = "剩余有效期（秒）") long expiresIn,
        @Schema(description = "当前用户") UserView user) {
}
