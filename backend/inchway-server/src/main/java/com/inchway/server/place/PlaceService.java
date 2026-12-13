package com.inchway.server.place;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.geo.CoordTransformer;
import com.inchway.common.geo.Crs;
import com.inchway.common.geo.LngLat;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 按名称搜地点：调高德 Web服务的输入提示（/v3/assistant/inputtips），限定城市。
 * 高德返回 GCJ-02，按请求的 crs 换算后返回（铁律 1）。
 *
 * <p>日志里只记异常类型、不记异常内容：HTTP 客户端的异常信息里带完整请求地址，地址里有 Key。
 */
public class PlaceService {

    static final int MAX_RESULTS = 10;
    static final int MAX_KEYWORD = 40;

    private static final Logger log = LoggerFactory.getLogger(PlaceService.class);

    @Schema(description = "地点联想结果")
    public record PlaceSuggestion(
            @Schema(description = "名称，如“花庄地铁站”") String name,
            @Schema(description = "地址，如“7号线;八通线”；没有时为 null", nullable = true) String address,
            @Schema(description = "所在区县，如“北京市通州区”；没有时为 null", nullable = true) String district,
            @Schema(description = "经度（按请求的 crs）") double lng,
            @Schema(description = "纬度（按请求的 crs）") double lat) {
    }

    private final AmapProperties props;
    private final RestClient http;
    private final ObjectMapper mapper;

    public PlaceService(AmapProperties props, RestClient.Builder http, ObjectMapper mapper) {
        this.props = props;
        this.http = http.build();
        this.mapper = mapper;
    }

    /**
     * @param near 优先返回这个点附近的结果（按 crs），可为 null
     */
    public List<PlaceSuggestion> suggest(String keyword, Crs crs, LngLat near) {
        String q = keyword == null ? "" : keyword.trim();
        if (q.isEmpty() || q.length() > MAX_KEYWORD) {
            throw new BizException(ErrorCode.PARAM_INVALID, "搜索词要 1–" + MAX_KEYWORD + " 个字");
        }
        if (!props.configured()) {
            throw new BizException(ErrorCode.THIRD_PARTY_ERROR, "地点搜索没有配置（deploy/.env 的 AMAP_SERVICE_KEY）");
        }
        UriComponentsBuilder b = UriComponentsBuilder.fromUriString(trimSlash(props.baseUrl()) + "/v3/assistant/inputtips")
                .queryParam("key", props.serviceKey())
                .queryParam("keywords", q)
                .queryParam("datatype", "all");
        if (props.city() != null && !props.city().isBlank()) {
            b.queryParam("city", props.city()).queryParam("citylimit", "true");
        }
        if (near != null) {
            LngLat g = CoordTransformer.fromWgs84(CoordTransformer.toWgs84(near, crs), Crs.GCJ02);
            b.queryParam("location", String.format(Locale.ROOT, "%.6f,%.6f", g.lng(), g.lat()));
        }
        URI uri = b.encode().build().toUri();

        String body;
        try {
            body = http.get().uri(uri).retrieve().body(String.class);
        } catch (RestClientException e) {
            log.warn("调用高德输入提示失败：{}", e.getClass().getSimpleName());
            throw new BizException(ErrorCode.THIRD_PARTY_ERROR, "地点搜索暂时不可用，请稍后再试");
        }
        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (IOException e) {
            throw new BizException(ErrorCode.THIRD_PARTY_ERROR, "地点搜索返回的内容无法解析");
        }
        if (!"1".equals(root.path("status").asText())) {
            log.warn("高德输入提示返回失败：info={} infocode={}", root.path("info").asText(), root.path("infocode").asText());
            throw new BizException(ErrorCode.THIRD_PARTY_ERROR, "地点搜索暂时不可用，请稍后再试");
        }

        List<PlaceSuggestion> out = new ArrayList<>();
        for (JsonNode tip : root.path("tips")) {
            // 公交线路等没有坐标的提示，location 是空数组或空字符串，跳过
            String loc = tip.path("location").isTextual() ? tip.path("location").asText() : "";
            String[] parts = loc.split(",");
            if (parts.length != 2) {
                continue;
            }
            LngLat gcj;
            try {
                gcj = new LngLat(Double.parseDouble(parts[0]), Double.parseDouble(parts[1]));
            } catch (NumberFormatException e) {
                continue;
            }
            LngLat p = CoordTransformer.fromWgs84(CoordTransformer.toWgs84(gcj, Crs.GCJ02), crs);
            out.add(new PlaceSuggestion(tip.path("name").asText(), text(tip.path("address")),
                    text(tip.path("district")), p.lng(), p.lat()));
            if (out.size() >= MAX_RESULTS) {
                break;
            }
        }
        return out;
    }

    /** 高德把空值写成空数组，统一换成 null。 */
    private static String text(JsonNode n) {
        return n.isTextual() && !n.asText().isBlank() ? n.asText() : null;
    }

    private static String trimSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
