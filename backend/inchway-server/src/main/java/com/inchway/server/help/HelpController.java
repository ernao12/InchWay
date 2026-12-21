package com.inchway.server.help;

import cn.dev33.satoken.stp.StpUtil;
import com.inchway.common.api.ApiResponse;
import com.inchway.common.geo.Crs;
import com.inchway.server.help.HelpDtos.CreateRequest;
import com.inchway.server.help.HelpDtos.CreateResult;
import com.inchway.server.help.HelpDtos.HelpView;
import com.inchway.server.help.HelpDtos.LocationRequest;
import com.inchway.server.help.HelpDtos.NearbyHelpView;
import com.inchway.server.help.HelpDtos.PresenceView;
import com.inchway.server.user.UserEntity;
import com.inchway.server.user.UserService;
import com.inchway.server.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 一键呼叫志愿者（规划 §4.6 {@code /help-requests}、§4.5(b)）。服务端推送走 WebSocket {@code /ws?token=…}：
 * HELP_NEW、HELP_ACCEPTED、HELP_ARRIVED、HELP_FINISHED、HELP_CANCELLED、HELP_ESCALATED、LOC_UPDATE。
 */
@RestController
@Tag(name = "求助", description = "发起求助、志愿者接单、位置共享、结束或取消；志愿者上下线")
public class HelpController {

    private final HelpService help;
    private final UserService users;

    public HelpController(HelpService help, UserService users) {
        this.help = help;
        this.users = users;
    }

    @PostMapping("/api/v1/help-requests")
    @Operation(summary = "发起求助",
            description = "必须带请求头 Idempotency-Key；向 1 公里内在线、空闲的志愿者推送，60 秒无人接单扩大到 3 公里，"
                    + "仍无人接单结束广播（HELP_ESCALATED）。一个人同时只能有一个进行中的求助。"
                    + "要先同意“求助与位置共享”（HELP），否则 403 A0313")
    public ApiResponse<CreateResult> create(@Valid @RequestBody CreateRequest request,
                                            @RequestHeader("Idempotency-Key") String idempotencyKey) {
        return ApiResponse.ok(help.create(caller(), request, idempotencyKey), TraceIdFilter.current());
    }

    @GetMapping("/api/v1/help-requests/current")
    @Operation(summary = "我进行中的求助", description = "作为求助者或接单志愿者；没有时 data 为 null（应用重新打开时恢复界面用）")
    public ApiResponse<HelpView> current(
            @Parameter(description = "坐标系：GCJ02（默认）或 WGS84") @RequestParam(required = false) String crs) {
        return ApiResponse.ok(help.current(caller(), Crs.parse(crs)).orElse(null), TraceIdFilter.current());
    }

    @GetMapping("/api/v1/help-requests/nearby")
    @Operation(summary = "附近正在广播的求助", description = "志愿者用：半径覆盖到自己位置的求助，按距离排序（推送断线时轮询）；"
            + "要先同意“求助与位置共享”（HELP），否则 403 A0313")
    public ApiResponse<List<NearbyHelpView>> nearby(
            @RequestParam double lng, @RequestParam double lat,
            @Parameter(description = "坐标系：GCJ02（默认）或 WGS84") @RequestParam(required = false) String crs) {
        return ApiResponse.ok(help.nearby(caller(), new LocationRequest(lng, lat, crs)), TraceIdFilter.current());
    }

    @GetMapping("/api/v1/help-requests/{id}")
    @Operation(summary = "求助详情", description = "只有求助者和接单志愿者能看；含对方最新位置和双方距离")
    public ApiResponse<HelpView> detail(@PathVariable long id,
                                        @Parameter(description = "坐标系") @RequestParam(required = false) String crs) {
        return ApiResponse.ok(help.detail(caller(), id, Crs.parse(crs)), TraceIdFilter.current());
    }

    @PostMapping("/api/v1/help-requests/{id}/accept")
    @Operation(summary = "志愿者接单", description = "先到先得；要先上线，且在求助的广播范围内；"
            + "要先同意“求助与位置共享”（HELP），否则 403 A0313")
    public ApiResponse<HelpView> accept(@PathVariable long id,
                                        @Parameter(description = "坐标系") @RequestParam(required = false) String crs) {
        return ApiResponse.ok(help.accept(caller(), id, Crs.parse(crs)), TraceIdFilter.current());
    }

    @PostMapping("/api/v1/help-requests/{id}/location")
    @Operation(summary = "共享位置", description = "接单后双方每 3–5 秒上报一次，转发给对方；相距 15 米以内自动判定到达")
    public ApiResponse<HelpView> location(@PathVariable long id, @RequestBody LocationRequest request) {
        return ApiResponse.ok(help.location(caller(), id, request), TraceIdFilter.current());
    }

    @PostMapping("/api/v1/help-requests/{id}/arrive")
    @Operation(summary = "志愿者确认到达", description = "已接单 → 服务中")
    public ApiResponse<HelpView> arrive(@PathVariable long id,
                                        @Parameter(description = "坐标系") @RequestParam(required = false) String crs) {
        return ApiResponse.ok(help.arrive(caller(), id, Crs.parse(crs)), TraceIdFilter.current());
    }

    @PostMapping("/api/v1/help-requests/{id}/finish")
    @Operation(summary = "结束服务", description = "求助者或志愿者；共享位置随即删除")
    public ApiResponse<HelpView> finish(@PathVariable long id,
                                        @Parameter(description = "坐标系") @RequestParam(required = false) String crs) {
        return ApiResponse.ok(help.finish(caller(), id, Crs.parse(crs)), TraceIdFilter.current());
    }

    @PostMapping("/api/v1/help-requests/{id}/cancel")
    @Operation(summary = "取消求助", description = "求助者在广播中或接单后可取消；志愿者在接单后、到达前可取消")
    public ApiResponse<HelpView> cancel(@PathVariable long id,
                                        @Parameter(description = "坐标系") @RequestParam(required = false) String crs) {
        return ApiResponse.ok(help.cancel(caller(), id, Crs.parse(crs)), TraceIdFilter.current());
    }

    @PostMapping("/api/v1/volunteers/me/online")
    @Operation(summary = "志愿者上线 / 心跳", description = "每 10 秒上报一次位置；60 秒没有心跳自动算下线；"
            + "要先同意“求助与位置共享”（HELP），否则 403 A0313")
    public ApiResponse<PresenceView> online(@RequestBody LocationRequest request) {
        return ApiResponse.ok(help.online(caller(), request), TraceIdFilter.current());
    }

    @PostMapping("/api/v1/volunteers/me/offline")
    @Operation(summary = "志愿者下线")
    public ApiResponse<PresenceView> offline() {
        return ApiResponse.ok(help.offline(caller()), TraceIdFilter.current());
    }

    @GetMapping("/api/v1/volunteers/me/presence")
    @Operation(summary = "志愿者在线状态")
    public ApiResponse<PresenceView> presence() {
        return ApiResponse.ok(help.presence(caller()), TraceIdFilter.current());
    }

    private HelpService.Caller caller() {
        UserEntity u = users.get(StpUtil.getLoginIdAsLong());
        return new HelpService.Caller(u.getId(), u.getRole());
    }
}
