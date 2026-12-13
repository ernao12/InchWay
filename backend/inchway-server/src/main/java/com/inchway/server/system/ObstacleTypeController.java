package com.inchway.server.system;

import com.inchway.common.api.ApiResponse;
import com.inchway.server.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 分类体系（只读）。管理端的修改接口 {@code PUT /api/v1/admin/obstacle-types} 随参数配置（FR-W09）一起做。 */
@RestController
@RequestMapping("/api/v1/obstacle-types")
@Tag(name = "分类体系", description = "障碍分类与融合、路由参数（规划 §3.3）")
public class ObstacleTypeController {

    private final ObstacleTypeRepository repository;

    public ObstacleTypeController(ObstacleTypeRepository repository) {
        this.repository = repository;
    }

    @GetMapping
    @Operation(summary = "列出全部障碍类型",
            description = "小程序修改 AI 识别出的类型、AI 服务拼提示词、Web 端展示时使用")
    public ApiResponse<List<ObstacleTypeView>> list() {
        return ApiResponse.ok(repository.findAll(), TraceIdFilter.current());
    }
}
