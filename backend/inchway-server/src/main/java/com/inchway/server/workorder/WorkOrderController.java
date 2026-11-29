package com.inchway.server.workorder;

import cn.dev33.satoken.stp.StpUtil;
import com.inchway.common.api.ApiResponse;
import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.api.PageResult;
import com.inchway.common.geo.Crs;
import com.inchway.server.user.UserEntity;
import com.inchway.server.user.UserService;
import com.inchway.server.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.io.IOException;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 工单闭环（FR-W05，规划 §4.6 {@code /admin/work-orders/**}）。处置单位账号只能看、只能操作本单位的工单。 */
@RestController
@RequestMapping("/api/v1/admin/work-orders")
@Tag(name = "工单", description = "自动建单、派单、接单、处置、整改、验收")
public class WorkOrderController {

    private final WorkOrderService orders;
    private final UserService users;

    public WorkOrderController(WorkOrderService orders, UserService users) {
        this.orders = orders;
        this.users = users;
    }

    @GetMapping
    @Operation(summary = "工单列表", description = "超时的排前面，其余按时限由近到远；处置单位只看到本单位的")
    public ApiResponse<PageResult<WorkOrderSummary>> list(
            @Parameter(description = "按状态筛选") @RequestParam(required = false) WorkOrderStatus status,
            @Parameter(description = "按处置单位筛选（处置单位账号忽略此项）") @RequestParam(required = false) Long orgId,
            @Parameter(description = "只看超时的") @RequestParam(defaultValue = "false") boolean overdue,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(orders.list(viewer(), status, orgId, overdue, page, size), TraceIdFilter.current());
    }

    @GetMapping("/{id}")
    @Operation(summary = "工单详情", description = "流转记录（含整改照片）、同一位置的历史事件、当前用户能做的操作")
    public ApiResponse<WorkOrderDetail> detail(
            @PathVariable long id,
            @Parameter(description = "坐标系：GCJ02（默认）或 WGS84") @RequestParam(required = false) String crs) {
        return ApiResponse.ok(orders.detail(id, viewer(), Crs.parse(crs)), TraceIdFilter.current());
    }

    @PostMapping("/{id}/dispatch")
    @Operation(summary = "派单", description = "待派单 → 已派单；运营、超级管理员")
    public ApiResponse<WorkOrderSummary> dispatch(@PathVariable long id,
                                                  @Valid @RequestBody WorkOrderRequests.DispatchRequest request) {
        return ApiResponse.ok(orders.dispatch(id, request.orgId(), request.comment(), viewer()),
                TraceIdFilter.current());
    }

    @PostMapping("/{id}/return")
    @Operation(summary = "退回", description = "已派单 → 待派单（不是本单位职责）；所属处置单位")
    public ApiResponse<WorkOrderSummary> returnToDispatch(@PathVariable long id,
                                                          @Valid @RequestBody WorkOrderRequests.ReturnRequest request) {
        return ApiResponse.ok(orders.returnToDispatch(id, request.comment(), viewer()), TraceIdFilter.current());
    }

    @PostMapping("/{id}/accept")
    @Operation(summary = "接单", description = "已派单 → 已接单；所属处置单位")
    public ApiResponse<WorkOrderSummary> accept(@PathVariable long id) {
        return ApiResponse.ok(orders.accept(id, viewer()), TraceIdFilter.current());
    }

    @PostMapping("/{id}/start")
    @Operation(summary = "开始处置", description = "已接单 → 处置中；所属处置单位")
    public ApiResponse<WorkOrderSummary> start(@PathVariable long id) {
        return ApiResponse.ok(orders.start(id, viewer()), TraceIdFilter.current());
    }

    @PostMapping(value = "/{id}/rectification", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "上传整改照片", description = "处置中 → 待验收；所属处置单位；照片 JPEG 或 PNG，最大 10 MB")
    public ApiResponse<WorkOrderSummary> rectify(
            @PathVariable long id,
            @Parameter(description = "整改后的照片") @RequestPart("photo") MultipartFile photo,
            @Parameter(description = "整改说明") @RequestParam(required = false) String comment) {
        if (comment != null && comment.length() > 200) {
            throw new BizException(ErrorCode.PARAM_INVALID, "整改说明最长 200 个字符");
        }
        byte[] bytes;
        try {
            bytes = photo.getBytes();
        } catch (IOException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "照片读取失败", e);
        }
        return ApiResponse.ok(orders.rectify(id, bytes, comment, viewer()), TraceIdFilter.current());
    }

    @PostMapping("/{id}/verify")
    @Operation(summary = "验收", description = "待验收 → 办结（事件转为已处置）或回到处置中；运营、审核员、超级管理员")
    public ApiResponse<WorkOrderSummary> verify(@PathVariable long id,
                                                @Valid @RequestBody WorkOrderRequests.VerifyRequest request) {
        return ApiResponse.ok(orders.verify(id, request.passed(), request.comment(), viewer()),
                TraceIdFilter.current());
    }

    private WorkOrderService.Viewer viewer() {
        UserEntity u = users.get(StpUtil.getLoginIdAsLong());
        return new WorkOrderService.Viewer(u.getId(), u.getRole(), u.getOrgId());
    }
}
