package com.inchway.server.user;

import io.swagger.v3.oas.annotations.media.Schema;

/** 用户的接口视图（不含密码哈希、微信 openid）。 */
@Schema(description = "用户")
public record UserView(
        @Schema(description = "用户 ID") long id,
        @Schema(description = "用户名", example = "public1") String username,
        @Schema(description = "显示名", example = "小李") String displayName,
        @Schema(description = "角色", example = "PUBLIC") String role,
        @Schema(description = "所属组织 ID，处置单位账号才有", nullable = true) Long orgId,
        @Schema(description = "状态：ACTIVE 或 DISABLED") String status) {

    public static UserView of(UserEntity u) {
        return new UserView(u.getId(), u.getUsername(), u.getDisplayName(), u.getRole(), u.getOrgId(), u.getStatus());
    }
}
