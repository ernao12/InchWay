package com.inchway.server.review;

import io.swagger.v3.oas.annotations.media.Schema;

/** 原图的临时链接；每次申请都记审计（规划 §7.3）。 */
@Schema(description = "原图的临时链接")
public record OriginalPhotoView(
        @Schema(description = "原图链接") String url,
        @Schema(description = "链接有效期（秒）") long expiresInSeconds) {
}
