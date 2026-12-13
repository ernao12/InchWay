package com.inchway.netimport;

import com.inchway.netimport.Network.NetEdge;
import com.inchway.netimport.Network.NetNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 地铁站建模（规划 §5.6）：站厅一个节点（路由终点），每个出入口一个节点；
 * 出入口到站厅按公开信息建竖向边：楼梯总有，有直梯建 ELEVATOR（停用的直梯人工封闭并写明原因），扶梯按运行方向建。
 * 出入口位置取 OSM 的 railway=subway_entrance（ref 是编号），不在路网上的就近接到路网。
 */
public final class StationBuilder {

    /** 出入口离路网超过这个距离就当作数据有问题。 */
    static final double MAX_LINK_M = 80;
    /** 找 OSM 出入口时，离站厅的最大距离。 */
    static final double MAX_ENTRANCE_M = 500;
    /** 出入口到站厅的楼梯、通道折算长度（在水平距离上加）。 */
    static final double VERTICAL_EXTRA_M = 15;

    private final OsmData osm;

    public StationBuilder(OsmData osm) {
        this.osm = osm;
    }

    /**
     * 把车站加进 net。zoneIndex 决定程序补的节点和边的编号段：−(zoneIndex + 1) × 1,000,000 往下数。
     */
    public void addStation(Network net, Config.StationSpec st, int zoneIndex) {
        double[] hall = st.hall();
        long base = -(long) (zoneIndex + 1) * 1_000_000L;
        int[] seq = {0};
        long hallId = base - (++seq[0]);
        net.addNode(new NetNode(hallId, "STATION_HALL", hall[0], hall[1], st.zone()));

        List<String> missing = new ArrayList<>();
        List<Config.EntranceSpec> specs = st.entrances().stream()
                .sorted(Comparator.comparing(Config.EntranceSpec::code)).toList();
        for (Config.EntranceSpec es : specs) {
            double[] at;
            Long osmId = null;
            if (es.at() != null) {
                at = es.at();
            } else {
                OsmData.Node n = findEntrance(es.code(), hall);
                if (n == null) {
                    missing.add(es.code());
                    continue;
                }
                at = new double[] {n.lng(), n.lat()};
                osmId = n.id();
            }
            NetNode existing = osmId == null ? null : net.node(osmId);
            long entId;
            if (existing != null && st.zone().equals(existing.zone)) {
                existing.type = "METRO_ENTRANCE";
                entId = existing.id;
            } else {
                entId = osmId != null ? osmId : base - (++seq[0]);
                NetNode near = nearestJunction(net, st.zone(), at);
                double d = near == null ? Double.MAX_VALUE : Geo.distanceM(at[0], at[1], near.lng, near.lat);
                if (d > MAX_LINK_M) {
                    throw new IllegalStateException("%s %s 口离路网 %.0f 米，超过 %.0f 米，检查出入口位置或片区范围"
                            .formatted(st.name(), es.code(), d, MAX_LINK_M));
                }
                net.addNode(new NetNode(entId, "METRO_ENTRANCE", at[0], at[1], st.zone()));
                List<double[]> link = List.of(new double[] {near.lng, near.lat}, at);
                NetEdge linkEdge = new NetEdge(base - (++seq[0]), near.id, entId, "FOOTWAY", d, null, null, null, false,
                        null, null, null, link, st.zone());
                linkEdge.origin = "STATION";
                net.addEdge(linkEdge);
            }

            double horizontal = Geo.distanceM(at[0], at[1], hall[0], hall[1]);
            double length = horizontal + VERTICAL_EXTRA_M;
            List<double[]> down = List.of(at, hall);
            List<double[]> up = List.of(hall, at);
            net.addEdge(vertical(base - (++seq[0]), entId, hallId, "STAIRS", length, down, st.zone()));
            if (es.elevator()) {
                long eid = base - (++seq[0]);
                net.addEdge(vertical(eid, entId, hallId, "ELEVATOR", length, down, st.zone()));
                if (!es.elevatorWorking()) {
                    // 原因只写设施本身，哪个站哪个口由边本身可知（路线说明里拼成“A 口直梯暂停使用”）
                    String why = es.note() == null ? "" : "（" + es.note() + "）";
                    net.closures.add(new Network.Closure(eid, "直梯暂停使用" + why));
                }
            }
            String esc = es.escalatorOrNone().toUpperCase(Locale.ROOT);
            if (esc.equals("DOWN") || esc.equals("BOTH")) {
                net.addEdge(vertical(base - (++seq[0]), entId, hallId, "ESCALATOR", length, down, st.zone()));
            }
            if (esc.equals("UP") || esc.equals("BOTH")) {
                net.addEdge(vertical(base - (++seq[0]), hallId, entId, "ESCALATOR", length, up, st.zone()));
            }
            net.entrances.add(new Network.Entrance(st.name(), es.code(), entId, es.elevator(), esc, es.ramp(),
                    st.verifiedAt()));
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException(st.name() + " 的出入口 " + missing
                    + " 在 OSM 数据里找不到（railway=subway_entrance + ref），请在 stations.json 里用 at 手工给位置");
        }
    }

    private static NetEdge vertical(long id, long source, long target, String type, double length,
                                    List<double[]> coords, String zone) {
        NetEdge e = new NetEdge(id, source, target, type, length, null, null, null, false, null, null, null, coords, zone);
        e.origin = "STATION";
        return e;
    }

    /** 各出入口的位置（OSM 或手工给的），找不到的不在结果里；用来在生成路网时预留接入点。 */
    public List<double[]> entrancePositions(Config.StationSpec st) {
        List<double[]> out = new ArrayList<>();
        for (Config.EntranceSpec es : st.entrances()) {
            if (es.at() != null) {
                out.add(es.at());
            } else {
                OsmData.Node n = findEntrance(es.code(), st.hall());
                if (n != null) {
                    out.add(new double[] {n.lng(), n.lat()});
                }
            }
        }
        return out;
    }

    /** OSM 里 ref 等于编号的地铁出入口（容忍“A口”“A 口”“Exit A”这类写法），取离站厅最近的。 */
    OsmData.Node findEntrance(String code, double[] hall) {
        OsmData.Node best = null;
        double bestD = MAX_ENTRANCE_M;
        for (OsmData.Node n : osm.nodes()) {
            if (!"subway_entrance".equals(n.tag("railway")) || !code.equalsIgnoreCase(normalizeRef(n.tag("ref")))) {
                continue;
            }
            double d = Geo.distanceM(n.lng(), n.lat(), hall[0], hall[1]);
            if (d < bestD || (d == bestD && best != null && n.id() < best.id())) {
                best = n;
                bestD = d;
            }
        }
        return best;
    }

    static String normalizeRef(String ref) {
        if (ref == null) {
            return "";
        }
        // 先去掉“出口”再去掉“口”，否则“A出口”会剩下“A出”
        return ref.trim().replaceFirst("(?i)^exit\\s*", "").replaceFirst("出口$", "").replace("口", "").trim();
    }

    private static NetNode nearestJunction(Network net, String zone, double[] at) {
        NetNode best = null;
        double bestD = Double.MAX_VALUE;
        for (NetNode n : net.nodes()) {
            if (!zone.equals(n.zone) || !"JUNCTION".equals(n.type)) {
                continue;
            }
            double d = Geo.distanceM(at[0], at[1], n.lng, n.lat);
            if (d < bestD) {
                best = n;
                bestD = d;
            }
        }
        return best;
    }
}
