package com.inchway.common.geo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class LocalProjectionTest {

    @Test
    @DisplayName("按经度选 CGCS2000 3 度带：114°E → EPSG:4547（规划 §4.7 的例子）")
    void picksZoneByLongitude() {
        assertEquals(4547, LocalProjection.epsgForLongitude(114.0));
        assertEquals(4548, LocalProjection.epsgForLongitude(116.404));  // 北京，中央经线 117°E
        assertEquals(4549, LocalProjection.epsgForLongitude(121.4737)); // 上海，中央经线 120°E
        assertEquals(4534, LocalProjection.epsgForLongitude(75.0));
        assertEquals(4554, LocalProjection.epsgForLongitude(135.0));
    }

    @Test
    @DisplayName("超出 75°E–135°E 时报错（如洛杉矶）")
    void rejectsLongitudeOutsideChinaZones() {
        assertThrows(IllegalArgumentException.class, () -> LocalProjection.epsgForLongitude(-118.24));
        assertThrows(IllegalArgumentException.class, () -> LocalProjection.epsgForLongitude(140));
    }

    @Test
    @DisplayName("配置了 LOCAL_SRID 时以配置为准，留空则自动计算")
    void configuredSridWins() {
        assertEquals(4549, LocalProjection.resolve("4549", 114.0));
        assertEquals(4547, LocalProjection.resolve("", 114.0));
        assertEquals(4547, LocalProjection.resolve(null, 114.0));
        assertThrows(IllegalArgumentException.class, () -> LocalProjection.resolve("abc", 114.0));
    }
}
