package com.inchway.server.volunteer;

import com.inchway.server.help.HelpTypes.NeedType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;

/** 志愿者申请与审核（FR-W10、FR-U08）。只收擅长的求助类型和一句自我介绍，不收身份证号、手机号。 */
public final class VolunteerDtos {

    private VolunteerDtos() {
    }

    /** 志愿者资格状态。 */
    public enum Status {
        PENDING, APPROVED, REJECTED, SUSPENDED
    }

    @Schema(description = "申请成为志愿者")
    public record ApplyRequest(
            @Schema(description = "擅长的求助类型，至少选一项") @NotEmpty List<NeedType> skills,
            @Schema(description = "自我介绍，最多 200 字", nullable = true) @Size(max = 200) String intro) {
    }

    @Schema(description = "审核意见：驳回时必填（告诉申请人原因），停用时可选", nullable = true)
    public record ReviewRequest(
            @Schema(description = "原因", nullable = true) @Size(max = 200) String comment) {
    }

    @Schema(description = "我的志愿者申请")
    public record ApplicationView(
            @Schema(description = "状态：PENDING 审核中、APPROVED 已通过、REJECTED 已驳回、SUSPENDED 已停用") Status status,
            @Schema(description = "擅长的求助类型") List<NeedType> skills,
            @Schema(description = "求助类型名称") List<String> skillLabels,
            @Schema(description = "自我介绍", nullable = true) String intro,
            @Schema(description = "申请时间") OffsetDateTime appliedAt,
            @Schema(description = "审核时间", nullable = true) OffsetDateTime reviewedAt,
            @Schema(description = "驳回或停用的原因", nullable = true) String reviewComment) {
    }

    @Schema(description = "管理端看到的一条志愿者申请")
    public record AdminView(
            @Schema(description = "用户 ID") long userId,
            @Schema(description = "用户名") String username,
            @Schema(description = "显示名") String displayName,
            @Schema(description = "当前角色") String role,
            @Schema(description = "资格状态") Status status,
            @Schema(description = "擅长的求助类型") List<NeedType> skills,
            @Schema(description = "求助类型名称") List<String> skillLabels,
            @Schema(description = "自我介绍", nullable = true) String intro,
            @Schema(description = "申请时间") OffsetDateTime appliedAt,
            @Schema(description = "审核时间", nullable = true) OffsetDateTime reviewedAt,
            @Schema(description = "审核人", nullable = true) String reviewerName,
            @Schema(description = "驳回或停用的原因", nullable = true) String reviewComment) {
    }
}
