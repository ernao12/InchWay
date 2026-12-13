package com.inchway.server.place;

import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.geo.CoordTransformer;
import com.inchway.common.geo.Crs;
import com.inchway.common.geo.LngLat;
import com.inchway.server.place.PlaceService.PlaceSuggestion;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class PlaceServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AmapProperties PROPS =
            new AmapProperties("test-key", "北京", "https://amap.example/", Duration.ofSeconds(5));

    /** 高德输入提示的返回：一条正常、一条公交线路没有坐标、一条地址是空数组。 */
    private static final String REPLY = """
            {"status":"1","info":"OK","infocode":"10000","count":"3","tips":[
              {"name":"花庄地铁站","district":"北京市通州区","address":"7号线;八通线","location":"116.695181,39.856522"},
              {"name":"八通线","district":"北京市","address":[],"location":[]},
              {"name":"环球影城","district":"北京市通州区","address":[],"location":"116.680000,39.850000"}
            ]}
            """;

    @Test
    @DisplayName("按名称搜地点：限定城市，跳过没有坐标的提示，空地址记为 null；按请求的坐标系返回")
    void suggest() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(startsWith("https://amap.example/v3/assistant/inputtips?")))
                .andExpect(queryParam("key", "test-key"))
                .andExpect(queryParam("city", "%E5%8C%97%E4%BA%AC"))
                .andExpect(queryParam("citylimit", "true"))
                .andRespond(withSuccess(REPLY, MediaType.APPLICATION_JSON));
        server.expect(requestTo(startsWith("https://amap.example/v3/assistant/inputtips?")))
                .andRespond(withSuccess(REPLY, MediaType.APPLICATION_JSON));
        PlaceService places = new PlaceService(PROPS, builder, MAPPER);

        List<PlaceSuggestion> gcj = places.suggest(" 花庄 ", Crs.GCJ02, null);
        assertEquals(2, gcj.size(), "公交线路没有坐标，不返回");
        assertEquals("花庄地铁站", gcj.get(0).name());
        assertEquals("7号线;八通线", gcj.get(0).address());
        assertEquals(116.695181, gcj.get(0).lng(), 1e-9);
        assertNull(gcj.get(1).address(), "高德把空地址写成空数组");

        List<PlaceSuggestion> wgs = places.suggest("花庄", Crs.WGS84, null);
        LngLat expected = CoordTransformer.gcj02ToWgs84(new LngLat(116.695181, 39.856522));
        assertEquals(expected.lng(), wgs.get(0).lng(), 1e-9);
        assertEquals(expected.lat(), wgs.get(0).lat(), 1e-9);
        assertTrue(Math.abs(wgs.get(0).lng() - 116.695181) > 0.001, "北京的 GCJ-02 偏移约几百米");
        server.verify();
    }

    @Test
    @DisplayName("给了附近的点时把它换成 GCJ-02 传给高德，优先返回附近的结果")
    void nearPointBiasesResults() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        LngLat near = CoordTransformer.wgs84ToGcj02(new LngLat(116.689, 39.855));
        server.expect(requestTo(startsWith("https://amap.example/v3/assistant/inputtips?")))
                .andExpect(queryParam("location", String.format(java.util.Locale.ROOT, "%.6f,%.6f", near.lng(), near.lat())))
                .andRespond(withSuccess(REPLY, MediaType.APPLICATION_JSON));
        new PlaceService(PROPS, builder, MAPPER).suggest("地铁", Crs.WGS84, new LngLat(116.689, 39.855));
        server.verify();
    }

    @Test
    @DisplayName("搜索词为空或太长、没配 Key 时直接报错；高德出错或返回失败时报第三方服务错误")
    void failures() {
        PlaceService places = new PlaceService(PROPS, RestClient.builder(), MAPPER);
        assertEquals(ErrorCode.PARAM_INVALID, assertThrows(BizException.class,
                () -> places.suggest("  ", Crs.GCJ02, null)).errorCode());
        assertEquals(ErrorCode.PARAM_INVALID, assertThrows(BizException.class,
                () -> places.suggest("很".repeat(41), Crs.GCJ02, null)).errorCode());

        PlaceService noKey = new PlaceService(new AmapProperties("", "北京", "https://amap.example", null),
                RestClient.builder(), MAPPER);
        assertEquals(ErrorCode.THIRD_PARTY_ERROR, assertThrows(BizException.class,
                () -> noKey.suggest("花庄", Crs.GCJ02, null)).errorCode());

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(startsWith("https://amap.example/"))).andRespond(withServerError());
        server.expect(requestTo(startsWith("https://amap.example/")))
                .andRespond(withSuccess("{\"status\":\"0\",\"info\":\"INVALID_USER_KEY\",\"infocode\":\"10001\"}",
                        MediaType.APPLICATION_JSON));
        PlaceService failing = new PlaceService(PROPS, builder, MAPPER);
        BizException e = assertThrows(BizException.class, () -> failing.suggest("花庄", Crs.GCJ02, null));
        assertEquals(ErrorCode.THIRD_PARTY_ERROR, e.errorCode());
        assertTrue(!e.getMessage().contains("test-key"), "错误信息里不能带 Key");
        assertEquals(ErrorCode.THIRD_PARTY_ERROR, assertThrows(BizException.class,
                () -> failing.suggest("花庄", Crs.GCJ02, null)).errorCode());
        server.verify();
    }
}
