package com.inchway.netimport;

import static com.inchway.netimport.Fixtures.ids;
import static com.inchway.netimport.Fixtures.tags;
import static com.inchway.netimport.Fixtures.way;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class OsmTagsTest {

    private static boolean walk(boolean allowPrivate, String... kv) {
        return OsmTags.walkable(way(1, ids(1, 2), kv), allowPrivate);
    }

    @Test
    @DisplayName("收录规则：机动车道不收；快速路、自行车道只有标了可步行或有人行道才收；人行道单独画了的道路不收；私有道路看片区设置")
    void walkable() {
        assertTrue(walk(false, "highway", "residential"));
        assertTrue(walk(false, "highway", "footway"));
        assertFalse(walk(false, "highway", "motorway"));
        assertFalse(walk(false, "highway", "construction"));
        assertFalse(walk(false, "building", "yes"));
        assertFalse(walk(false, "highway", "pedestrian", "area", "yes"));
        assertFalse(walk(false, "highway", "trunk"));
        assertTrue(walk(false, "highway", "trunk", "sidewalk", "both"));
        assertFalse(walk(false, "highway", "cycleway"));
        assertTrue(walk(false, "highway", "cycleway", "foot", "designated"));
        assertFalse(walk(false, "highway", "secondary", "sidewalk", "separate"));
        assertFalse(walk(false, "highway", "footway", "foot", "no"));
        assertFalse(walk(false, "highway", "service", "access", "private"));
        assertTrue(walk(true, "highway", "service", "access", "private"));
        assertTrue(walk(false, "highway", "service", "access", "private", "foot", "yes"));
        assertFalse(walk(true, "highway", "service", "access", "no"));
        assertFalse(walk(false, "highway", "footway", "indoor", "yes"));
    }

    @Test
    @DisplayName("边类型：台阶、扶梯、带轮椅坡道的台阶、过街、人行道、普通步道")
    void edgeTypes() {
        assertEquals("STAIRS", OsmTags.attrs(way(1, ids(1, 2), "highway", "steps")).type());
        assertEquals("ESCALATOR", OsmTags.attrs(way(1, ids(1, 2), "highway", "steps", "conveying", "forward")).type());
        assertEquals("RAMP", OsmTags.attrs(way(1, ids(1, 2), "highway", "steps", "ramp:wheelchair", "yes")).type());
        assertEquals("CROSSING", OsmTags.attrs(way(1, ids(1, 2), "highway", "footway", "footway", "crossing")).type());
        assertEquals("CROSSING", OsmTags.attrs(way(1, ids(1, 2), "highway", "path", "crossing", "zebra")).type());
        assertEquals("SIDEWALK", OsmTags.attrs(way(1, ids(1, 2), "highway", "footway", "footway", "sidewalk")).type());
        assertEquals("SIDEWALK", OsmTags.attrs(way(1, ids(1, 2), "highway", "tertiary", "sidewalk", "left")).type());
        assertEquals("FOOTWAY", OsmTags.attrs(way(1, ids(1, 2), "highway", "residential")).type());
        assertEquals("ELEVATOR", OsmTags.attrs(way(1, ids(1, 2), "highway", "elevator")).type());
    }

    @Test
    @DisplayName("过街信号灯：明确有、明确没有、不清楚三种")
    void crossingSignal() {
        assertEquals(Boolean.TRUE, OsmTags.crossingSignal(tags("crossing", "traffic_signals")));
        assertEquals(Boolean.TRUE, OsmTags.crossingSignal(tags("crossing:signals", "yes")));
        assertEquals(Boolean.FALSE, OsmTags.crossingSignal(tags("crossing", "zebra")));
        assertNull(OsmTags.crossingSignal(tags("crossing", "yes")));
        assertEquals(Boolean.TRUE, OsmTags.sound(tags("traffic_signals:sound", "locate")));
        assertEquals(Boolean.FALSE, OsmTags.sound(tags("traffic_signals:sound", "no")));
    }

    @Test
    @DisplayName("数值解析：宽度、坡度、路缘高差、路面")
    void numbers() {
        assertEquals(1.5, OsmTags.width(tags("width", "1.5 m")));
        assertEquals(1.5, OsmTags.width(tags("width", "1,5")));
        assertEquals(0.8, OsmTags.width(tags("width", "80 cm")));
        assertNull(OsmTags.width(tags("width", "narrow")));
        assertEquals(1.2, OsmTags.width(tags("est_width", "1.2")));

        assertEquals(-6.0, OsmTags.incline("-6%"));
        assertEquals(Math.tan(Math.toRadians(5)) * 100, OsmTags.incline("5°"), 1e-9);
        assertNull(OsmTags.incline("up"));

        assertEquals(2.0, OsmTags.kerbCm(tags("kerb", "lowered")));
        assertEquals(12.0, OsmTags.kerbCm(tags("kerb", "raised")));
        assertEquals(0.0, OsmTags.kerbCm(tags("kerb", "flush")));
        assertEquals(3.0, OsmTags.kerbCm(tags("kerb:height", "0.03")));
        assertEquals(4.0, OsmTags.kerbCm(tags("kerb", "raised", "kerb:height", "4 cm")), "有实测高度时以实测为准");
        assertNull(OsmTags.kerbCm(tags("kerb", "yes")));

        assertEquals("PAVED", OsmTags.surface("asphalt"));
        assertEquals("BRICK", OsmTags.surface("paving_stones"));
        assertEquals("GRAVEL", OsmTags.surface("compacted"));
        assertNull(OsmTags.surface("unknown_value"));
    }
}
