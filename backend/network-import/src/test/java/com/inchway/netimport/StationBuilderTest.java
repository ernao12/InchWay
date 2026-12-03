package com.inchway.netimport;

import static com.inchway.netimport.Fixtures.ids;
import static com.inchway.netimport.Fixtures.lat;
import static com.inchway.netimport.Fixtures.lng;
import static com.inchway.netimport.Fixtures.node;
import static com.inchway.netimport.Fixtures.way;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class StationBuilderTest {

    /** 一条东西向的路（1-2-3）；A 口在路上（节点 2），B 口在路北 20 米（不在路网上）。 */
    private static OsmData osm() {
        return new OsmData()
                .add(node(1, -200, 0)).add(node(3, 200, 0))
                .add(node(2, 0, 0, "railway", "subway_entrance", "ref", "A口"))
                .add(node(9, 150, 20, "railway", "subway_entrance", "ref", "B"))
                .add(node(10, -150, 20, "railway", "subway_entrance", "ref", "B"))   // 更远的同名出入口不选
                .add(way(1, ids(1, 2, 3), "highway", "residential"));
    }

    private static Network network(OsmData osm) {
        Network net = new Network();
        new NetworkBuilder(osm).buildZone(net, Fixtures.box("S", false));
        return net;
    }

    private static Config.StationSpec station(Config.EntranceSpec... entrances) {
        return new Config.StationSpec("测试站", "S", new double[] {lng(100), lat(-60)}, "2026-12-02",
                List.of("测试来源"), List.of(entrances));
    }

    @Test
    @DisplayName("出入口取 OSM 的 subway_entrance：在路网上的直接用，不在的就近接上；手工位置也能用；竖向边按设施建")
    void buildsEntrancesAndVerticalLinks() {
        OsmData osm = osm();
        Network net = network(osm);
        new StationBuilder(osm).addStation(net, station(
                new Config.EntranceSpec("A", true, false, true, "NONE", null, "数据版本 2026-10-29"),
                new Config.EntranceSpec("B", false, null, false, "DOWN", null, null),
                new Config.EntranceSpec("C", true, null, true, "UP", new double[] {lng(-180), lat(10)}, null)), 0);

        Map<String, Network.Entrance> byCode = net.entrances().stream()
                .collect(Collectors.toMap(Network.Entrance::code, e -> e));
        assertEquals(2L, byCode.get("A").nodeId(), "A 口就在路上，用 OSM 节点");
        assertEquals("METRO_ENTRANCE", net.node(2).type());
        assertEquals(9L, byCode.get("B").nodeId(), "同名出入口取离站厅近的");
        assertTrue(byCode.get("C").nodeId() < 0, "手工位置的出入口用负数编号");

        long hall = net.nodes().stream().filter(n -> "STATION_HALL".equals(n.type())).findFirst().orElseThrow().id();
        assertEquals(-1_000_001L, hall);

        // B 口不在路网上：接一条 FOOTWAY 到最近的路网节点（3，约 54 米）
        Network.NetEdge link = net.edges().stream()
                .filter(e -> "FOOTWAY".equals(e.type()) && e.target() == 9).findFirst().orElseThrow();
        assertEquals(3L, link.source());
        assertEquals(53.9, link.lengthM(), 0.5);
        assertEquals("STATION", link.origin());

        Map<String, List<Network.NetEdge>> vertical = net.edges().stream()
                .filter(e -> e.source() == hall || e.target() == hall)
                .collect(Collectors.groupingBy(e -> e.type() + ":" + (e.target() == hall ? "进站" : "出站")));
        assertEquals(3, vertical.get("STAIRS:进站").size(), "每个口都有楼梯");
        assertEquals(2, vertical.get("ELEVATOR:进站").size(), "A、C 口有直梯");
        assertEquals(1, vertical.get("ESCALATOR:进站").size(), "B 口扶梯进站方向向下");
        assertEquals(1, vertical.get("ESCALATOR:出站").size(), "C 口扶梯只往上（出站方向）");

        assertEquals(1, net.closures().size(), "A 口直梯停用，人工封闭");
        Network.Closure c = net.closures().get(0);
        assertEquals("直梯暂停使用（数据版本 2026-10-29）", c.note());
        assertEquals("ELEVATOR", net.edge(c.edgeId()).type());
        assertEquals(2L, net.edge(c.edgeId()).source());
    }

    @Test
    @DisplayName("出入口靠近一条长路的中间时，路在离出入口最近的节点处断开，出入口就近接上，而不是接到远处的路口")
    void anchorsSplitLongWays() {
        // 一条 600 米的路，中间节点 22 不是路口；出入口在 22 北边 30 米，离两端都有 300 米
        OsmData osm = new OsmData()
                .add(node(21, -300, 0)).add(node(22, 0, 0)).add(node(23, 300, 0))
                .add(node(29, 0, 30, "railway", "subway_entrance", "ref", "A"))
                .add(way(2, ids(21, 22, 23), "highway", "footway"));
        Config.StationSpec st = new Config.StationSpec("测试站", "S", new double[] {lng(0), lat(80)}, null, null,
                List.of(new Config.EntranceSpec("A", false, null, false, null, null, null)));
        StationBuilder sb = new StationBuilder(osm);
        Network net = new Network();
        new NetworkBuilder(osm).buildZone(net, Fixtures.box("S", false), sb.entrancePositions(st));
        sb.addStation(net, st, 0);

        assertEquals(2, net.edges().stream().filter(e -> e.id() / 1000 == 2).count(), "路在 22 处断成两段");
        Network.NetEdge link = net.edges().stream()
                .filter(e -> "FOOTWAY".equals(e.type()) && e.target() == 29).findFirst().orElseThrow();
        assertEquals(22L, link.source());
        assertEquals(30, link.lengthM(), 0.5);
    }

    @Test
    @DisplayName("OSM 里找不到、也没手工给位置的出入口报错，提示用 at 补")
    void missingEntrance() {
        OsmData osm = osm();
        Network net = network(osm);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> new StationBuilder(osm)
                .addStation(net, station(new Config.EntranceSpec("D", false, null, false, null, null, null)), 0));
        assertTrue(e.getMessage().contains("[D]") && e.getMessage().contains("at"), e.getMessage());
    }

    @Test
    @DisplayName("出入口离路网太远时报错")
    void tooFarFromNetwork() {
        OsmData osm = osm();
        Network net = network(osm);
        assertThrows(IllegalStateException.class, () -> new StationBuilder(osm).addStation(net, station(
                new Config.EntranceSpec("E", false, null, false, null, new double[] {lng(0), lat(300)}, null)), 0));
    }

    @Test
    @DisplayName("出入口编号的写法：A口、A 口、Exit A、A出口都认作 A")
    void normalizeRef() {
        assertEquals("A", StationBuilder.normalizeRef("A口"));
        assertEquals("A", StationBuilder.normalizeRef("A 口"));
        assertEquals("A", StationBuilder.normalizeRef("Exit A"));
        assertEquals("A", StationBuilder.normalizeRef("A出口"));
        assertEquals("", StationBuilder.normalizeRef(null));
    }
}
