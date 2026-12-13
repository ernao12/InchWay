package com.inchway.common.geo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CoordTransformerTest {

    /** 中国几个城市附近的 WGS-84 点，用来检查偏移量和往返误差。 */
    private static final LngLat[] CHINA = {
        new LngLat(116.404, 39.915),   // 北京
        new LngLat(121.4737, 31.2304), // 上海
        new LngLat(113.2644, 23.1291), // 广州
        new LngLat(104.0665, 30.5723), // 成都
        new LngLat(87.6168, 43.8256),  // 乌鲁木齐
        new LngLat(113.88667, 22.87944) // 鸿蒙模拟器的默认定位附近
    };

    @Test
    @DisplayName("与公开实现的参考值一致（coordtransform 项目 README 的示例）")
    void matchesPublishedReference() {
        LngLat gcj = CoordTransformer.wgs84ToGcj02(new LngLat(116.404, 39.915));
        assertEquals(116.41024449916938, gcj.lng(), 1e-8);
        assertEquals(39.91640428150164, gcj.lat(), 1e-8);
    }

    @Test
    @DisplayName("中国境内偏移几百米，量级在 50–1000 m 之间")
    void offsetIsHundredsOfMetres() {
        for (LngLat w : CHINA) {
            LngLat g = CoordTransformer.wgs84ToGcj02(w);
            double metres = approxDistanceMetres(w, g);
            assertTrue(metres > 50 && metres < 1000, w + " 的偏移是 " + metres + " m");
        }
    }

    @Test
    @DisplayName("往返误差小于 1e-8 度（约 1 毫米）")
    void roundTripIsPrecise() {
        for (LngLat w : CHINA) {
            LngLat back = CoordTransformer.gcj02ToWgs84(CoordTransformer.wgs84ToGcj02(w));
            assertEquals(w.lng(), back.lng(), 1e-8, "经度 " + w);
            assertEquals(w.lat(), back.lat(), 1e-8, "纬度 " + w);
        }
    }

    @Test
    @DisplayName("中国境外不偏移（洛杉矶、东京）")
    void noOffsetOutsideChina() {
        LngLat la = new LngLat(-118.2437, 34.0522);
        LngLat tokyo = new LngLat(139.6917, 35.6895);
        assertSame(la, CoordTransformer.wgs84ToGcj02(la));
        assertSame(tokyo, CoordTransformer.gcj02ToWgs84(tokyo));
    }

    @Test
    @DisplayName("按声明的坐标系转换：WGS84 原样返回，GCJ02 做转换")
    void convertsByDeclaredCrs() {
        LngLat p = new LngLat(116.404, 39.915);
        assertSame(p, CoordTransformer.toWgs84(p, Crs.WGS84));
        assertSame(p, CoordTransformer.fromWgs84(p, Crs.WGS84));
        LngLat gcj = CoordTransformer.fromWgs84(p, Crs.GCJ02);
        LngLat back = CoordTransformer.toWgs84(gcj, Crs.GCJ02);
        assertEquals(p.lng(), back.lng(), 1e-8);
        assertEquals(p.lat(), back.lat(), 1e-8);
    }

    @Test
    @DisplayName("crs 参数解析：不区分大小写，空值默认 GCJ02，未知值报错")
    void parsesCrsParameter() {
        assertEquals(Crs.GCJ02, Crs.parse(null));
        assertEquals(Crs.GCJ02, Crs.parse(" "));
        assertEquals(Crs.WGS84, Crs.parse("wgs84"));
        assertEquals(Crs.WGS84, Crs.parse("WGS-84"));
        assertEquals(Crs.GCJ02, Crs.parse("gcj02"));
        assertThrows(IllegalArgumentException.class, () -> Crs.parse("BD09"));
    }

    @Test
    @DisplayName("经纬度范围校验")
    void validatesRange() {
        assertThrows(IllegalArgumentException.class, () -> new LngLat(181, 0));
        assertThrows(IllegalArgumentException.class, () -> new LngLat(0, -91));
        assertThrows(IllegalArgumentException.class, () -> new LngLat(Double.NaN, 0));
    }

    /** 小范围内的近似距离（等距圆柱投影），只用于检查量级。 */
    private static double approxDistanceMetres(LngLat a, LngLat b) {
        double r = 6_371_000;
        double x = Math.toRadians(b.lng() - a.lng()) * Math.cos(Math.toRadians((a.lat() + b.lat()) / 2));
        double y = Math.toRadians(b.lat() - a.lat());
        return r * Math.sqrt(x * x + y * y);
    }
}
