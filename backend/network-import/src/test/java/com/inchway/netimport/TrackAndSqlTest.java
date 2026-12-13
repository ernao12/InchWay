package com.inchway.netimport;

import static com.inchway.netimport.Fixtures.ids;
import static com.inchway.netimport.Fixtures.lat;
import static com.inchway.netimport.Fixtures.lng;
import static com.inchway.netimport.Fixtures.node;
import static com.inchway.netimport.Fixtures.way;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.inchway.common.geo.CoordTransformer;
import com.inchway.common.geo.LngLat;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TrackAndSqlTest {

    private static Network straightRoad() {
        OsmData osm = new OsmData()
                .add(node(1, -400, 0)).add(node(2, 0, 0)).add(node(3, 400, 0))
                .add(way(1, ids(1, 2, 3), "highway", "footway", "name", "O'Hare 路"));
        Network net = new Network();
        new NetworkBuilder(osm).buildZone(net, Fixtures.box("T", false));
        return net;
    }

    private static List<double[]> trackAlongRoad() {
        List<double[]> pts = new ArrayList<>();
        for (int x = -300; x <= 300; x += 20) {
            pts.add(new double[] {lng(x), lat(3)});   // 沿路走，偏 3 米
        }
        return pts;
    }

    @Test
    @DisplayName("轨迹坐标系核对：WGS-84 的轨迹贴着路网；同一条轨迹换成 GCJ-02 后会被认出来")
    void detectsDatum() {
        Network net = straightRoad();
        List<double[]> wgs = trackAlongRoad();
        TrackCheck.Result r1 = TrackCheck.check(wgs, net, "T");
        assertEquals("WGS-84", r1.verdict());
        assertEquals(3, r1.meanIfWgs84M(), 0.5);

        List<double[]> gcj = wgs.stream().map(p -> {
            LngLat g = CoordTransformer.wgs84ToGcj02(new LngLat(p[0], p[1]));
            return new double[] {g.lng(), g.lat()};
        }).toList();
        TrackCheck.Result r2 = TrackCheck.check(gcj, net, "T");
        assertTrue(r2.verdict().startsWith("GCJ-02"), r2.toString());
        assertTrue(r2.meanIfWgs84M() > 100, "GCJ-02 在北京偏几百米");
        assertTrue(r2.toString().contains("个轨迹点"), "只输出统计，不输出坐标");
    }

    @Test
    @DisplayName("GPX 解析：lat、lon 属性顺序不限")
    void parseGpx() {
        String xml = """
                <gpx><trk><trkseg>
                  <trkpt lat="39.8" lon="116.8"><time>2026-11-25T12:00:00Z</time></trkpt>
                  <trkpt lon="116.9" lat="39.9"/>
                </trkseg></trk></gpx>
                """;
        List<double[]> pts = TrackCheck.parseGpx(xml);
        assertEquals(2, pts.size());
        assertEquals(116.9, pts.get(1)[0]);
        assertEquals(39.9, pts.get(1)[1]);
    }

    @Test
    @DisplayName("迁移脚本：先删上一版试点路网再插入；单引号转义；人工封闭展开到 6 个画像")
    void sqlScript() {
        Network net = straightRoad();
        net.zones.set(0, new Network.Zone("T", "测试'片区", net.zones().get(0).wkt()));
        long anyEdge = net.edges().iterator().next().id();
        net.closures.add(new Network.Closure(anyEdge, "B 口直梯暂停使用"));
        String sql = SqlWriter.write(net, "2026-12-01T00:00:00Z", List.of("维基百科"));

        assertTrue(sql.startsWith("-- 试点路网：network-import 自动生成"));
        assertTrue(sql.contains("ODbL"));
        assertTrue(sql.indexOf("DELETE FROM ped_edge WHERE zone IS NOT NULL;")
                < sql.indexOf("INSERT INTO ped_edge"), "先删后插");
        assertTrue(sql.contains("('T', '测试''片区', ST_GeomFromText('POLYGON(("));
        assertTrue(sql.contains("INSERT INTO ped_node (id, node_type, zone, geom) VALUES\n  (1, 'JUNCTION', 'T', "
                + "ST_SetSRID(ST_MakePoint(116.7953"), sql.substring(0, Math.min(sql.length(), 2000)));
        assertTrue(sql.contains("(1000, 1, 3, 'FOOTWAY', 800.00, 0.00, NULL, NULL, FALSE, NULL, NULL, NULL, 'T', 'OSM', "
                + "ST_GeomFromText('LINESTRING("));
        long closures = sql.lines().filter(l -> l.contains("'B 口直梯暂停使用'")).count();
        assertEquals(6, closures);
        assertTrue(sql.contains("UPDATE obstacle_event o SET edge_id = NULL"));
    }
}
