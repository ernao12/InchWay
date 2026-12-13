package com.inchway.server.user;

import com.inchway.common.api.ApiResponse;
import com.inchway.server.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Comparator;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 管理端：组织列表（派单时选处置单位）。责任区的绘制与编辑（FR-W08）以后在这里加。 */
@RestController
@RequestMapping("/api/v1/admin/orgs")
@Tag(name = "组织", description = "处置单位、运营方等组织")
public class AdminOrgController {

    private final OrgMapper orgs;

    public AdminOrgController(OrgMapper orgs) {
        this.orgs = orgs;
    }

    /** 组织概况（不含责任区几何）。 */
    @Schema(description = "组织")
    public record OrgView(
            @Schema(description = "组织 ID") long id,
            @Schema(description = "名称") String name,
            @Schema(description = "类型：MUNICIPAL 市政、PROPERTY 物业、METRO 地铁运营、BIKE_SHARING 共享单车企业、NGO 公益组织、PLATFORM 平台")
            String orgType) {
    }

    @GetMapping
    @Operation(summary = "组织列表", description = "派单时选择处置单位用")
    public ApiResponse<List<OrgView>> list() {
        List<OrgView> list = orgs.selectList(null).stream()
                .map(o -> new OrgView(o.getId(), o.getName(), o.getOrgType()))
                .sorted(Comparator.comparing(OrgView::name))
                .toList();
        return ApiResponse.ok(list, TraceIdFilter.current());
    }
}
