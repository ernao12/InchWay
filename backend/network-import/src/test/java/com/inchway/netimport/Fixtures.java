package com.inchway.netimport;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 测试用的手工 OSM 数据：以 (116.80, 39.80) 为原点，按米给偏移。 */
final class Fixtures {

    static final double LNG0 = 116.80;
    static final double LAT0 = 39.80;

    private Fixtures() {
    }

    static double lng(double eastM) {
        return LNG0 + Geo.degLng(eastM, LAT0);
    }

    static double lat(double northM) {
        return LAT0 + Geo.degLat(northM);
    }

    /** tags 按 键, 值, 键, 值… 给。 */
    static OsmData.Node node(long id, double eastM, double northM, String... tags) {
        return new OsmData.Node(id, lng(eastM), lat(northM), tags(tags));
    }

    static OsmData.Way way(long id, List<Long> nodes, String... tags) {
        return new OsmData.Way(id, nodes, tags(tags));
    }

    static List<Long> ids(long... ids) {
        return Arrays.stream(ids).boxed().toList();
    }

    static Map<String, String> tags(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    /** 片区：原点周围 [-500, 500] 米的矩形。 */
    static Config.ZoneSpec box(String code, boolean allowPrivate, Long... excluded) {
        return box(code, allowPrivate, 0.0, excluded);
    }

    /** gapM：补缺口的距离；其他测试用 0（不补），专门测补缺口时再给。 */
    static Config.ZoneSpec box(String code, boolean allowPrivate, Double gapM, Long... excluded) {
        return new Config.ZoneSpec(code, "测试片区", new double[] {lng(-500), lat(-500), lng(500), lat(500)}, null,
                null, null, allowPrivate, List.of(), List.of(excluded), gapM, List.of());
    }

    /** 带人工连接的片区（不补缺口）。 */
    static Config.ZoneSpec boxWithLinks(String code, List<Config.LinkSpec> links) {
        return new Config.ZoneSpec(code, "测试片区", new double[] {lng(-500), lat(-500), lng(500), lat(500)}, null,
                null, null, false, List.of(), List.of(), 0.0, links);
    }
}
