package com.inchway.server.privacy;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import java.time.OffsetDateTime;
import java.util.List;

/** 隐私与单独同意接口的请求与响应（SRS SEC-05）。 */
public final class ConsentDtos {

    private ConsentDtos() {
    }

    @Schema(description = "授予单独同意")
    public record GrantRequest(
            @Schema(description = "同意文本的版本号，当前为 v1", example = "v1")
            @NotBlank(message = "请提供同意文本版本号") String policyVersion) {
    }

    @Schema(description = "一项敏感个人信息的单独同意状态和说明")
    public record ConsentView(
            @Schema(description = "授权范围：HELP 或 PROFILE") ConsentScope scope,
            @Schema(description = "标题") String title,
            @Schema(description = "用途说明") String purpose,
            @Schema(description = "涉及的信息") List<String> dataItems,
            @Schema(description = "撤回同意的后果") String revokeEffect,
            @Schema(description = "当前是否有效同意") boolean granted,
            @Schema(description = "已记录的同意文本版本号；从未同意时为 null", nullable = true) String policyVersion,
            @Schema(description = "同意时间；从未同意时为 null", nullable = true) OffsetDateTime grantedAt,
            @Schema(description = "撤回时间；有效同意或从未同意时为 null", nullable = true) OffsetDateTime revokedAt) {
    }
}
