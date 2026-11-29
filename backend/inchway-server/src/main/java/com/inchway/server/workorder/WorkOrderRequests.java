package com.inchway.server.workorder;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** 工单操作的请求体。 */
public final class WorkOrderRequests {

    private WorkOrderRequests() {
    }

    /** 派单。 */
    @Schema(description = "派单")
    public record DispatchRequest(
            @Schema(description = "处置单位 ID") @NotNull(message = "请选择处置单位") Long orgId,
            @Schema(description = "说明") @Size(max = 200) String comment) {
    }

    /** 退回（不是本单位职责）。 */
    @Schema(description = "退回工单")
    public record ReturnRequest(
            @Schema(description = "退回原因") @NotBlank(message = "请填写退回原因") @Size(max = 200) String comment) {
    }

    /** 验收。 */
    @Schema(description = "验收工单")
    public record VerifyRequest(
            @Schema(description = "是否通过") @NotNull(message = "请选择验收结论") Boolean passed,
            @Schema(description = "说明（不通过时建议写明原因）") @Size(max = 200) String comment) {
    }
}
