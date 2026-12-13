package com.inchway.netimport;

import static com.inchway.netimport.Fixtures.ids;
import static com.inchway.netimport.Fixtures.node;
import static com.inchway.netimport.Fixtures.way;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class NetworkBuilderTest {

    /**
     * 十字路口：路线 1（1-2-3，东西向）和路线 2（4-2-5，南北向）在 2 相交；3 往东接台阶（路线 3）；
     * 5 往南接一段有信号灯和提示音的过街（路线 4，终点 7 是抬高的路缘）；
     * 3 往北接一段内部道路（路线 7，access=private，中间节点 12 是转门），一部分在片区外。
     */
    private static OsmData sample() {
        return new OsmData()
                .add(node(1, -100, 0)).add(node(2, 0, 0)).add(node(3, 100, 0))
                .add(node(4, 0, 100)).add(node(5, 0, -100))
                .add(node(6, 130, 0))
                .add(node(7, 0, -130, "kerb", "raised"))
                .add(node(8, -300, -300)).add(node(9, -300, -250))
                .add(node(10, 200, 200)).add(node(11, 300, 200))
                .add(node(12, 100, 50, "barrier", "turnstile")).add(node(13, 100, 120)).add(node(14, 100, 900))
                .add(node(15, 0, 40))
                .add(node(20, -100, 100)).add(node(21, -100, 200))
                .add(way(1, ids(1, 2, 3), "highway", "residential", "surface", "asphalt"))
                .add(way(2, ids(4, 15, 2, 5), "highway", "footway", "footway", "sidewalk", "tactile_paving", "yes",
                        "width", "2.5", "incline", "5%"))
                .add(way(3, ids(3, 6), "highway", "steps"))
                .add(way(4, ids(5, 7), "highway", "footway", "footway", "crossing", "crossing", "traffic_signals",
                        "traffic_signals:sound", "yes"))
                .add(way(5, ids(8, 9), "highway", "footway"))                 // 孤立碎片
                .add(way(6, ids(10, 11), "highway", "motorway"))              // 不收
                .add(way(7, ids(3, 12, 13, 14), "highway", "service", "access", "private"))
                .add(way(8, ids(15, 20), "highway", "steps", "conveying", "backward"))
                .add(way(9, ids(20, 21), "highway", "footway", "level", "-1"));   // 地下通道，不收
    }

    @Test
    @DisplayName("在路口和带信息的节点处断开；类型、坡度、盲道、过街信号与提示音、路缘、路障都从标签取到")
    void buildsSegmentsWithAttributes() {
        Network net = new Network();
        int kept = new NetworkBuilder(sample()).buildZone(net, Fixtures.box("T", true));

        Set<Long> edgeIds = net.edges().stream().map(Network.NetEdge::id).collect(Collectors.toSet());
        assertEquals(Set.of(1000L, 1001L, 2000L, 2001L, 2002L, 3000L, 4000L, 7000L, 7001L, 8000L), edgeIds);
        assertEquals(10, kept);

        assertEquals("FOOTWAY", net.edge(1000).type());
        assertEquals("PAVED", net.edge(1000).surface());
        assertEquals(100, net.edge(1000).lengthM(), 0.5);

        Network.NetEdge sidewalk = net.edge(2001);
        assertEquals("SIDEWALK", sidewalk.type());
        assertTrue(sidewalk.tactile());
        assertEquals(2.5, sidewalk.widthM());
        assertEquals(5.0, sidewalk.slopePct());

        assertEquals("STAIRS", net.edge(3000).type());
        assertNull(net.edge(3000).slopePct(), "台阶不按坡度算");

        Network.NetEdge crossing = net.edge(4000);
        assertEquals("CROSSING", crossing.type());
        assertEquals(Boolean.TRUE, crossing.signal());
        assertEquals(Boolean.TRUE, crossing.audibleSignal());
        assertEquals(12.0, crossing.kerbHeightCm(), "抬高的路缘记到过街边上");

        // 转门把路线 7 断成 3-12、12-13 两段（14 在片区外被截掉），较短的一段记净宽 0.6 米
        assertEquals(NetworkBuilder.BARRIER_WIDTH_M, net.edge(7000).widthM());
        assertNull(net.edge(7001).widthM());

        Network.NetEdge escalator = net.edge(8000);
        assertEquals("ESCALATOR", escalator.type());
        assertEquals(20, escalator.source(), "conveying=backward：按运行方向建边，从 20 到 15");
        assertEquals(15, escalator.target());
    }

    @Test
    @DisplayName("孤立碎片丢弃并记说明；机动车道、地下楼层不收；不允许私有道路时内部道路不收")
    void filtersAndComponents() {
        Network net = new Network();
        new NetworkBuilder(sample()).buildZone(net, Fixtures.box("T", false));
        Set<Long> ways = net.edges().stream().map(e -> e.id() / 1000).collect(Collectors.toSet());
        assertEquals(Set.of(1L, 2L, 3L, 4L, 8L), ways);
        assertTrue(net.notes().stream().anyMatch(n -> n.contains("丢弃了 1 条")), net.notes().toString());
        assertNull(net.node(8), "碎片的节点也不写入");
        assertNotNull(net.node(2));
        assertEquals("JUNCTION", net.node(2).type());
        assertEquals("T", net.node(2).zone());
    }

    @Test
    @DisplayName("补缺口：相距 25 米以内没连上的两条路用一条连接线连起来，每对碎片只连最近的一处；写 0 时不补")
    void closesGaps() {
        // 两条东西向的人行道，南北相距 15 米，互不相连；北边那条更长
        OsmData osm = new OsmData()
                .add(node(31, -200, 0)).add(node(32, 0, 0)).add(node(33, 200, 0))
                .add(node(41, -100, 15)).add(node(42, 10, 15)).add(node(43, 300, 15)).add(node(44, 400, 15))
                .add(way(3, ids(31, 32, 33), "highway", "footway"))
                .add(way(4, ids(41, 42, 43), "highway", "footway"))
                .add(way(5, ids(43, 44), "highway", "footway"));   // 北边是两条路线，节点更多
        Network net = new Network();
        new NetworkBuilder(osm).buildZone(net, Fixtures.box("G", false, 25.0));
        List<Network.NetEdge> connectors = net.edges().stream().filter(Network.NetEdge::connector).toList();
        assertEquals(1, connectors.size(), "两条路之间只连一处");
        Network.NetEdge c = connectors.get(0);
        assertEquals(Set.of(32L, 42L), Set.of(c.source(), c.target()), "连最近的一对节点（相距约 18 米）");
        assertEquals(18.0, c.lengthM(), 0.5);
        assertEquals(-1_500_001L, c.id());
        assertEquals(2, net.edges().stream().filter(e -> e.id() / 1000 == 3).count(), "南边那条在 32 处断开");
        assertTrue(net.notes().stream().anyMatch(n -> n.contains("补了 1 条连接线")), net.notes().toString());

        Network noGap = new Network();
        new NetworkBuilder(osm).buildZone(noGap, Fixtures.box("G", false, 0.0));
        assertTrue(noGap.edges().stream().noneMatch(Network.NetEdge::connector));
        assertNull(noGap.node(31), "不补缺口时短的那条被当作碎片丢弃");
    }

    @Test
    @DisplayName("人工核实的人行横道：两端吸附到最近的路线节点，路线在那里断开，建成带信号灯的过街边，来源记为 MANUAL")
    void manualLinks() {
        // 马路两侧各一条人行道（相距 40 米，超出补缺口的距离），中间一处核实过的人行横道
        OsmData osm = new OsmData()
                .add(node(51, -200, 0)).add(node(52, 0, 0)).add(node(53, 200, 0))
                .add(node(61, -200, 40)).add(node(62, 5, 40)).add(node(63, 200, 40))
                .add(way(5, ids(51, 52, 53), "highway", "footway", "footway", "sidewalk"))
                .add(way(6, ids(61, 62, 63), "highway", "footway", "footway", "sidewalk"));
        Config.LinkSpec link = new Config.LinkSpec(new double[] {Fixtures.lng(2), Fixtures.lat(3)},
                new double[] {Fixtures.lng(3), Fixtures.lat(36)}, null, true, "卫星图可见斑马线");
        Network net = new Network();
        new NetworkBuilder(osm).buildZone(net, Fixtures.boxWithLinks("M", List.of(link)));

        Network.NetEdge crossing = net.edges().stream().filter(e -> "MANUAL".equals(e.origin())).findFirst().orElseThrow();
        assertEquals("CROSSING", crossing.type());
        assertEquals(Boolean.TRUE, crossing.signal());
        assertEquals(Set.of(52L, 62L), Set.of(crossing.source(), crossing.target()));
        assertEquals(-1_700_001L, crossing.id());
        assertEquals(2, net.edges().stream().filter(e -> e.id() / 1000 == 5).count(), "南侧人行道在 52 处断开");
        assertEquals("OSM", net.edge(5000).origin());
        assertNotNull(net.node(61), "两侧连通后都保留");
        assertTrue(net.notes().stream().anyMatch(n -> n.contains("人工核实的连接")), net.notes().toString());

        Config.LinkSpec far = new Config.LinkSpec(new double[] {Fixtures.lng(0), Fixtures.lat(100)},
                new double[] {Fixtures.lng(0), Fixtures.lat(40)}, null, null, "太远");
        assertThrows(IllegalStateException.class,
                () -> new NetworkBuilder(osm).buildZone(new Network(), Fixtures.boxWithLinks("M", List.of(far))));
    }

    @Test
    @DisplayName("人工排除的路线不收")
    void excludedWays() {
        Network net = new Network();
        new NetworkBuilder(sample()).buildZone(net, Fixtures.box("T", true, 3L));
        assertNull(net.edge(3000));
        assertNotNull(net.edge(1000));
    }

    @Test
    @DisplayName("片区里没有可步行的路线时报错；同一节点落在两个片区时报错")
    void errors() {
        OsmData empty = new OsmData().add(node(1, 0, 0)).add(node(2, 10, 0)).add(way(1, ids(1, 2), "highway", "motorway"));
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new NetworkBuilder(empty).buildZone(new Network(), Fixtures.box("T", false)));
        assertTrue(e.getMessage().contains("没有可步行的路线"));

        Network net = new Network();
        NetworkBuilder nb = new NetworkBuilder(sample());
        nb.buildZone(net, Fixtures.box("A", true));
        assertThrows(IllegalStateException.class, () -> nb.buildZone(net, Fixtures.box("B", true)));
    }

    @Test
    @DisplayName("同样的输入生成同样的路网（边按编号排序后逐项相同）")
    void deterministic() {
        Network a = new Network();
        Network b = new Network();
        new NetworkBuilder(sample()).buildZone(a, Fixtures.box("T", true));
        new NetworkBuilder(sample()).buildZone(b, Fixtures.box("T", true));
        assertEquals(SqlWriter.write(a, null, List.of()), SqlWriter.write(b, null, List.of()));
    }
}
