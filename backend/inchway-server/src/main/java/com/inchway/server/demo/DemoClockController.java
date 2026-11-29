package com.inchway.server.demo;

import cn.dev33.satoken.stp.StpUtil;
import com.inchway.common.api.ApiResponse;
import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.server.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 演示时钟（FR-W11，规划 §4.6 {@code POST /admin/demo-clock}）。查看状态所有管理端角色都可以（页头角标用），
 * 调整只给运营和超级管理员；没启用演示时钟时调整接口返回参数错误。
 */
@RestController
@RequestMapping("/api/v1/admin/demo-clock")
@Tag(name = "演示时钟", description = "演示环境下加速时间，展示衰减过程（FR-W11）")
public class DemoClockController {

    private static final String[] CONTROL_ROLES = {"SUPER_ADMIN", "OPERATOR"};

    private final Clock clock;

    public DemoClockController(Clock clock) {
        this.clock = clock;
    }

    @GetMapping
    @Operation(summary = "演示时钟状态", description = "管理端页头据此显示“演示时钟 ×N”角标；没启用时 enabled 为 false")
    public ApiResponse<DemoClockView> status() {
        return ApiResponse.ok(view(), TraceIdFilter.current());
    }

    @PostMapping
    @Operation(summary = "调整演示时钟",
            description = "设置倍速、向前跳、复位到真实时间；只在 DEMO_CLOCK_ENABLED=true 时可用；运营、超级管理员")
    public ApiResponse<DemoClockView> update(@Valid @RequestBody DemoClockRequest request) {
        StpUtil.checkRoleOr(CONTROL_ROLES);
        if (!(clock instanceof DemoClock demo)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "演示时钟没有启用（设置 DEMO_CLOCK_ENABLED=true 后重启服务端）");
        }
        if (Boolean.TRUE.equals(request.reset())) {
            demo.reset();
        }
        if (request.advanceSeconds() != null) {
            demo.advance(Duration.ofSeconds(request.advanceSeconds()));
        }
        if (request.speed() != null) {
            demo.setSpeed(request.speed());
        }
        return ApiResponse.ok(view(), TraceIdFilter.current());
    }

    private DemoClockView view() {
        if (clock instanceof DemoClock demo) {
            return new DemoClockView(true, demo.speed(), odt(demo), demo.offset().toSeconds());
        }
        return new DemoClockView(false, 1, odt(clock), 0);
    }

    private static OffsetDateTime odt(Clock c) {
        return OffsetDateTime.ofInstant(c.instant(), ZoneOffset.UTC);
    }
}
