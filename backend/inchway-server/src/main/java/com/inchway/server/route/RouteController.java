package com.inchway.server.route;

import cn.dev33.satoken.stp.StpUtil;
import com.inchway.common.api.ApiResponse;
import com.inchway.common.geo.Crs;
import com.inchway.server.route.RouteDtos.PilotZoneView;
import com.inchway.server.route.RouteDtos.PlanRequest;
import com.inchway.server.route.RouteDtos.RoutePlan;
import com.inchway.server.route.RouteDtos.StationView;
import com.inchway.server.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 画像化路线规划（FR-U07、FR-S06，规划 §4.6 {@code POST /routes/plan}）。登录用户都能用。 */
@RestController
@RequestMapping("/api/v1/routes")
@Tag(name = "路线", description = "按出行画像规划避障路线，可与普通最短路对比；终点是地铁站时推荐出入口")
public class RouteController {

    private final RouteService routes;

    public RouteController(RouteService routes) {
        this.routes = routes;
    }

    @PostMapping("/plan")
    @Operation(summary = "路线规划",
            description = "起终点吸附到最近的路网节点（300 米内）；按画像的属性代价和沿途活事件的惩罚求最小代价路线，"
                    + "生效的阻断类障碍对该画像不可通行，疑似的只做软惩罚。"
                    + "同时记下这次规划因为障碍改道、绕开了哪些事件，给上报者的“帮助绕行”计数（不记规划者和起终点）。"
                    + "轮椅（WC_M、WC_E）、视障（VI）、老年（ELD）画像要先同意“残障状况与出行画像”（PROFILE），否则 403 A0314")
    public ApiResponse<RoutePlan> plan(@Valid @RequestBody PlanRequest request) {
        return ApiResponse.ok(routes.plan(request, StpUtil.getLoginIdAsLong()), TraceIdFilter.current());
    }

    @GetMapping("/zones")
    @Operation(summary = "试点片区", description = "路线只在片区内规划；起终点不在同一个片区时规划会直接提示。返回中心和外包框，供地图定位")
    public ApiResponse<List<PilotZoneView>> zones(
            @Parameter(description = "坐标系：GCJ02（默认）或 WGS84") @RequestParam(required = false) String crs) {
        return ApiResponse.ok(routes.zones(Crs.parse(crs)), TraceIdFilter.current());
    }

    @GetMapping("/stations")
    @Operation(summary = "地铁站列表", description = "路网里有出入口数据的地铁站，供选择终点")
    public ApiResponse<List<StationView>> stations(
            @Parameter(description = "坐标系：GCJ02（默认）或 WGS84") @RequestParam(required = false) String crs) {
        return ApiResponse.ok(routes.stations(Crs.parse(crs)), TraceIdFilter.current());
    }
}
