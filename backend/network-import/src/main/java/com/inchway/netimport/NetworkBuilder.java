package com.inchway.netimport;

import com.inchway.netimport.Network.NetEdge;
import com.inchway.netimport.Network.NetNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 从 OSM 数据生成一个片区的步行路网：
 * <ol>
 *   <li>收录片区内行人能走的路线（{@link OsmTags#walkable}），地下楼层（level 为负）的站内通道不收，站内结构按公开信息另建；</li>
 *   <li>在路口（两条以上路线共用的节点）、路线端点和带路缘、过街、路障等信息的节点处断开，每段一条边；</li>
 *   <li>补缺口：OSM 里人行道常和道路、路口差十几二十米没连上，相距 gapM（默认 25 米）以内的碎片用连接线连起来，每对碎片只连最近的一处；</li>
 *   <li>路缘高差记到相邻的过街边上，轮椅过不去的路障记为净宽 0.6 米；</li>
 *   <li>只保留最大的连通分量，其余碎片丢弃并记下说明。</li>
 * </ol>
 */
public final class NetworkBuilder {

    /** 一条 OSM 路线最多拆成多少段（边编号 = 路线编号 × 1000 + 段序号，双向扶梯的反向边再加 500）。 */
    static final int MAX_SEGMENTS = 500;
    static final double BARRIER_WIDTH_M = 0.6;
    static final double DEFAULT_GAP_M = 25;
    /** 人工连接的两端离路线节点的最大距离。 */
    static final double MAX_MANUAL_SNAP_M = 30;

    private final OsmData osm;

    public NetworkBuilder(OsmData osm) {
        this.osm = osm;
    }

    /** 生成一个片区，加进 net；返回保留的边数。 */
    public int buildZone(Network net, Config.ZoneSpec zone) {
        return buildZone(net, zone, List.of());
    }

    /**
     * 同上；anchors 是要接到路网上的点（地铁出入口），离每个点最近的路线节点也作为断点，
     * 这样出入口能接到几十米内的路上，而不是只能接到远处的路口。
     */
    public int buildZone(Network net, Config.ZoneSpec zone, List<double[]> anchors) {
        Geo.Area area = zone.area();
        net.zones.add(new Network.Zone(zone.code(), zone.name(), area.wkt()));
        Set<Long> excluded = new HashSet<>(zone.excluded());

        // 1. 每条路线在片区内的连续节点串
        Map<OsmData.Way, List<List<Long>>> runsByWay = new LinkedHashMap<>();
        Map<Long, Integer> usage = new HashMap<>();
        for (OsmData.Way w : osm.ways()) {
            if (excluded.contains(w.id()) || !OsmTags.walkable(w, zone.allowPrivate()) || underground(w)) {
                continue;
            }
            List<List<Long>> runs = new ArrayList<>();
            List<Long> cur = new ArrayList<>();
            for (long nid : w.nodes()) {
                OsmData.Node n = osm.node(nid);
                if (n != null && area.contains(n.lng(), n.lat())) {
                    cur.add(nid);
                } else {
                    if (cur.size() >= 2) {
                        runs.add(cur);
                    }
                    cur = new ArrayList<>();
                }
            }
            if (cur.size() >= 2) {
                runs.add(cur);
            }
            if (!runs.isEmpty()) {
                runsByWay.put(w, runs);
                runs.forEach(r -> r.forEach(nid -> usage.merge(nid, 1, Integer::sum)));
            }
        }

        // 离接入点最近的路线节点
        Set<Long> forced = new HashSet<>();
        for (double[] p : anchors) {
            long best = -1;
            double bestD = StationBuilder.MAX_LINK_M;
            for (long nid : usage.keySet()) {
                OsmData.Node n = osm.node(nid);
                double d = Geo.distanceM(p[0], p[1], n.lng(), n.lat());
                if (d < bestD || (d == bestD && nid < best)) {
                    best = nid;
                    bestD = d;
                }
            }
            if (best >= 0) {
                forced.add(best);
            }
        }

        // 人工核实的连接：两端吸附到最近的路线节点，也作为断点
        List<long[]> manual = new ArrayList<>();
        for (Config.LinkSpec link : zone.manualLinks()) {
            long a = nearestRunNode(usage.keySet(), link.from());
            long b = nearestRunNode(usage.keySet(), link.to());
            if (a < 0 || b < 0 || a == b) {
                throw new IllegalStateException("%s 的人工连接（%s）两端要各在路线节点 %.0f 米以内，且不能吸附到同一个节点"
                        .formatted(zone.code(), link.note(), MAX_MANUAL_SNAP_M));
            }
            manual.add(new long[] {a, b});
            forced.add(a);
            forced.add(b);
        }

        // 补缺口：连接线的两端也作为断点
        double gapM = zone.gapM() == null ? DEFAULT_GAP_M : zone.gapM();
        List<long[]> connectors = closeGaps(runsByWay.values(), gapM);
        connectors.forEach(c -> {
            forced.add(c[0]);
            forced.add(c[1]);
        });

        // 2. 在路口、接入点、连接线端点和带信息的节点处断开
        List<NetEdge> edges = new ArrayList<>();
        for (Map.Entry<OsmData.Way, List<List<Long>>> entry : runsByWay.entrySet()) {
            OsmData.Way w = entry.getKey();
            OsmTags.WayAttrs a = OsmTags.attrs(w);
            int seg = 0;
            for (List<Long> run : entry.getValue()) {
                int start = 0;
                for (int i = 1; i < run.size(); i++) {
                    long nid = run.get(i);
                    boolean last = i == run.size() - 1;
                    if (last || usage.getOrDefault(nid, 0) >= 2 || forced.contains(nid)
                            || OsmTags.splitNode(osm.node(nid).tags())) {
                        List<Long> part = run.subList(start, i + 1);
                        if (seg >= MAX_SEGMENTS) {
                            throw new IllegalStateException("路线 " + w.id() + " 拆出的段数超过 " + MAX_SEGMENTS);
                        }
                        if (!part.get(0).equals(part.get(part.size() - 1))) {
                            edges.addAll(segmentEdges(w, a, part, seg, zone.code()));
                        }
                        seg++;
                        start = i;
                    }
                }
            }
        }
        if (edges.isEmpty()) {
            throw new IllegalStateException("片区 " + zone.code() + " 里没有可步行的路线，检查范围和下载的数据");
        }
        long connectorBase = -(long) net.zones.size() * 1_000_000L - 500_000L;
        double longest = 0;
        for (int k = 0; k < connectors.size(); k++) {
            OsmData.Node a = osm.node(connectors.get(k)[0]);
            OsmData.Node b = osm.node(connectors.get(k)[1]);
            List<double[]> coords = List.of(new double[] {a.lng(), a.lat()}, new double[] {b.lng(), b.lat()});
            NetEdge c = new NetEdge(connectorBase - k - 1, a.id(), b.id(), "FOOTWAY", Geo.lengthM(coords), null, null,
                    null, false, null, null, null, coords, zone.code());
            c.origin = "GAP";
            longest = Math.max(longest, c.lengthM);
            edges.add(c);
        }
        if (!connectors.isEmpty()) {
            net.notes.add("%s：补了 %d 条连接线（最长 %.0f 米），把相距 %.0f 米以内、没连上的路连起来"
                    .formatted(zone.code(), connectors.size(), longest, gapM));
        }
        long manualBase = -(long) net.zones.size() * 1_000_000L - 700_000L;
        for (int k = 0; k < manual.size(); k++) {
            Config.LinkSpec spec = zone.manualLinks().get(k);
            OsmData.Node a = osm.node(manual.get(k)[0]);
            OsmData.Node b = osm.node(manual.get(k)[1]);
            List<double[]> coords = List.of(new double[] {a.lng(), a.lat()}, new double[] {b.lng(), b.lat()});
            String type = spec.typeOrDefault();
            NetEdge e = new NetEdge(manualBase - k - 1, a.id(), b.id(), type, Geo.lengthM(coords), null, null, null,
                    false, null, "CROSSING".equals(type) ? spec.signal() : null, null, coords, zone.code());
            e.origin = "MANUAL";
            edges.add(e);
        }
        if (!manual.isEmpty()) {
            net.notes.add("%s：补了 %d 条人工核实的连接".formatted(zone.code(), manual.size()));
        }

        // 3. 节点上的路缘和路障
        Map<Long, List<NetEdge>> byNode = new TreeMap<>();
        for (NetEdge e : edges) {
            byNode.computeIfAbsent(e.source, k -> new ArrayList<>()).add(e);
            byNode.computeIfAbsent(e.target, k -> new ArrayList<>()).add(e);
        }
        for (Map.Entry<Long, List<NetEdge>> entry : byNode.entrySet()) {
            Map<String, String> tags = osm.node(entry.getKey()).tags();
            List<NetEdge> adjacent = entry.getValue();
            Double kerb = OsmTags.kerbCm(tags);
            if (kerb != null) {
                List<NetEdge> crossings = adjacent.stream().filter(e -> "CROSSING".equals(e.type)).toList();
                for (NetEdge e : crossings.isEmpty() ? List.of(shortest(adjacent)) : crossings) {
                    e.kerbHeightCm = e.kerbHeightCm == null ? kerb : Math.max(e.kerbHeightCm, kerb);
                }
            }
            if (OsmTags.blockingBarrier(tags)) {
                NetEdge e = shortest(adjacent);
                e.widthM = e.widthM == null ? BARRIER_WIDTH_M : Math.min(e.widthM, BARRIER_WIDTH_M);
            }
        }

        // 4. 只留最大连通分量
        List<NetEdge> kept = largestComponent(edges);
        int dropped = edges.size() - kept.size();
        if (dropped > 0) {
            double droppedM = edges.stream().filter(e -> !kept.contains(e)).mapToDouble(e -> e.lengthM).sum();
            net.notes.add("%s：丢弃了 %d 条不和主路网相连的边（共 %.0f 米）".formatted(zone.code(), dropped, droppedM));
        }

        // 5. 写入
        for (NetEdge e : kept) {
            for (long nid : new long[] {e.source, e.target}) {
                if (net.node(nid) == null) {
                    OsmData.Node n = osm.node(nid);
                    net.addNode(new NetNode(nid, "JUNCTION", n.lng(), n.lat(), zone.code()));
                } else if (!zone.code().equals(net.node(nid).zone)) {
                    throw new IllegalStateException("节点 " + nid + " 同时落在两个片区里，片区范围不能重叠");
                }
            }
            net.addEdge(e);
        }
        return kept.size();
    }

    /** 离 p 最近、且在 MAX_MANUAL_SNAP_M 以内的路线节点；没有时返回 −1。 */
    private long nearestRunNode(java.util.Collection<Long> candidates, double[] p) {
        long best = -1;
        double bestD = MAX_MANUAL_SNAP_M;
        for (long nid : candidates) {
            OsmData.Node n = osm.node(nid);
            double d = Geo.distanceM(p[0], p[1], n.lng(), n.lat());
            if (d < bestD || (d == bestD && nid < best)) {
                best = nid;
                bestD = d;
            }
        }
        return best;
    }

    /**
     * 找出相距 gapM 以内的碎片之间的连接线：每对碎片取最近的一对节点，按距离从近到远连，已经连通的不再连（Kruskal）。
     * 返回 {节点甲, 节点乙}。
     */
    private List<long[]> closeGaps(java.util.Collection<List<List<Long>>> allRuns, double gapM) {
        if (gapM <= 0) {
            return List.of();
        }
        Map<Long, Long> parent = new HashMap<>();
        for (List<List<Long>> runs : allRuns) {
            for (List<Long> r : runs) {
                for (int i = 1; i < r.size(); i++) {
                    union(parent, r.get(i - 1), r.get(i));
                }
            }
        }
        List<Long> ids = new ArrayList<>(parent.keySet());
        java.util.Collections.sort(ids);
        int n = ids.size();
        long[] root = new long[n];
        double[] x = new double[n];
        double[] y = new double[n];
        for (int i = 0; i < n; i++) {
            root[i] = find(parent, ids.get(i));
            OsmData.Node node = osm.node(ids.get(i));
            x[i] = node.lng();
            y[i] = node.lat();
        }
        record Candidate(long a, long b, double d) {
        }
        Map<String, Candidate> best = new HashMap<>();
        double maxDegLat = Geo.degLat(gapM);
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                if (root[i] == root[j] || Math.abs(y[i] - y[j]) > maxDegLat) {
                    continue;
                }
                double d = Geo.distanceM(x[i], y[i], x[j], y[j]);
                if (d > gapM) {
                    continue;
                }
                String key = Math.min(root[i], root[j]) + "-" + Math.max(root[i], root[j]);
                Candidate c = best.get(key);
                if (c == null || d < c.d()) {
                    best.put(key, new Candidate(ids.get(i), ids.get(j), d));
                }
            }
        }
        List<Candidate> sorted = new ArrayList<>(best.values());
        sorted.sort(Comparator.comparingDouble(Candidate::d).thenComparingLong(Candidate::a)
                .thenComparingLong(Candidate::b));
        Map<Long, Long> merged = new HashMap<>();
        List<long[]> out = new ArrayList<>();
        for (Candidate c : sorted) {
            long ra = find(merged, find(parent, c.a()));
            long rb = find(merged, find(parent, c.b()));
            if (ra != rb) {
                union(merged, ra, rb);
                out.add(new long[] {c.a(), c.b()});
            }
        }
        return out;
    }

    /** 地下楼层（level 为负）的站内通道。 */
    private static boolean underground(OsmData.Way w) {
        String level = w.tag("level");
        return level != null && level.trim().startsWith("-");
    }

    private List<NetEdge> segmentEdges(OsmData.Way w, OsmTags.WayAttrs a, List<Long> part, int seg, String zone) {
        List<double[]> coords = new ArrayList<>();
        for (long nid : part) {
            OsmData.Node n = osm.node(nid);
            coords.add(new double[] {n.lng(), n.lat()});
        }
        double length = Geo.lengthM(coords);
        Boolean signal = a.signal();
        Boolean sound = a.audibleSignal();
        if ("CROSSING".equals(a.type())) {
            for (long nid : part) {
                Map<String, String> tags = osm.node(nid).tags();
                Boolean s = OsmTags.crossingSignal(tags);
                if (s != null && (signal == null || s)) {
                    signal = s;
                }
                Boolean snd = OsmTags.sound(tags);
                if (snd != null && (sound == null || snd)) {
                    sound = snd;
                }
            }
        }
        long id = w.id() * 1000 + seg;
        long first = part.get(0);
        long last = part.get(part.size() - 1);
        List<NetEdge> out = new ArrayList<>();
        String esc = a.escalatorDirection();
        if ("backward".equals(esc)) {
            out.add(edge(id, last, first, a, length, null, reversed(coords), signal, sound, zone));
        } else {
            out.add(edge(id, first, last, a, length, a.slopePct(), coords, signal, sound, zone));
            if ("reversible".equals(esc)) {
                out.add(edge(id + MAX_SEGMENTS, last, first, a, length, null, reversed(coords), signal, sound, zone));
            }
        }
        return out;
    }

    private static NetEdge edge(long id, long source, long target, OsmTags.WayAttrs a, double length, Double slope,
                                List<double[]> coords, Boolean signal, Boolean sound, String zone) {
        return new NetEdge(id, source, target, a.type(), length, slope, a.widthM(), a.surface(), a.tactile(), null,
                signal, sound, coords, zone);
    }

    private static List<double[]> reversed(List<double[]> coords) {
        List<double[]> r = new ArrayList<>(coords);
        java.util.Collections.reverse(r);
        return r;
    }

    private static NetEdge shortest(List<NetEdge> edges) {
        return edges.stream().min(Comparator.comparingDouble((NetEdge e) -> e.lengthM).thenComparingLong(e -> e.id))
                .orElseThrow();
    }

    /** 按节点数取最大的连通分量（并查集）。 */
    static List<NetEdge> largestComponent(List<NetEdge> edges) {
        Map<Long, Long> parent = new HashMap<>();
        for (NetEdge e : edges) {
            union(parent, e.source, e.target);
        }
        Map<Long, Integer> size = new HashMap<>();
        for (Long n : parent.keySet()) {
            size.merge(find(parent, n), 1, Integer::sum);
        }
        long root = size.entrySet().stream()
                .max(Map.Entry.<Long, Integer>comparingByValue().thenComparing(Map.Entry.comparingByKey(Comparator.reverseOrder())))
                .orElseThrow().getKey();
        return edges.stream().filter(e -> find(parent, e.source) == root).toList();
    }

    private static long find(Map<Long, Long> parent, long x) {
        long root = x;
        while (parent.getOrDefault(root, root) != root) {
            root = parent.get(root);
        }
        long cur = x;
        while (cur != root) {
            long next = parent.getOrDefault(cur, cur);
            parent.put(cur, root);
            cur = next;
        }
        parent.putIfAbsent(root, root);
        return root;
    }

    private static void union(Map<Long, Long> parent, long a, long b) {
        long ra = find(parent, a);
        long rb = find(parent, b);
        if (ra != rb) {
            parent.put(Math.max(ra, rb), Math.min(ra, rb));
        }
    }
}
