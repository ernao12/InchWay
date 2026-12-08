package com.inchway.server.place;

import com.inchway.common.api.ApiResponse;
import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.geo.Crs;
import com.inchway.common.geo.LngLat;
import com.inchway.server.place.PlaceService.PlaceSuggestion;
import com.inchway.server.web.TraceIdFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 按名称搜地点（规划 §7.4 路线页选终点）。登录用户都能用；高德 Web服务 Key 只在后端。 */
@RestController
@RequestMapping("/api/v1/places")
@Tag(name = "地点", description = "按名称搜地点（高德输入提示），路线页选终点用")
public class PlaceController {

    private final PlaceService places;

    public PlaceController(PlaceService places) {
        this.places = places;
    }

    @GetMapping("/suggest")
    @Operation(summary = "地点联想", description = "高德 Web服务输入提示，限定城市（默认北京），最多 10 条，没有坐标的提示不返回；"
            + "给了 lng、lat 时优先返回附近的结果")
    public ApiResponse<List<PlaceSuggestion>> suggest(
            @Parameter(description = "搜索词，1–40 个字", example = "花庄") @RequestParam String keyword,
            @Parameter(description = "坐标系：GCJ02（默认）或 WGS84") @RequestParam(required = false) String crs,
            @Parameter(description = "附近的点：经度（按 crs）") @RequestParam(required = false) Double lng,
            @Parameter(description = "附近的点：纬度（按 crs）") @RequestParam(required = false) Double lat) {
        if ((lng == null) != (lat == null)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "lng 和 lat 要一起给");
        }
        LngLat near = lng == null ? null : new LngLat(lng, lat);
        return ApiResponse.ok(places.suggest(keyword, Crs.parse(crs), near), TraceIdFilter.current());
    }
}
