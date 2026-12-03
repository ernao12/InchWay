package com.inchway.netimport;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 生成的步行路网，字段和 ped_node、ped_edge、metro_entrance、edge_penalty 对应（V1、V11）。
 * 节点编号用 OSM 节点编号；边编号用 OSM 路线编号 × 1000 + 段序号；程序补的节点和边用负数编号。
 */
public final class Network {

    public static final List<String> PROFILES = List.of("WC_M", "WC_E", "STR", "LUG", "VI", "ELD");

    public static final class NetNode {
        final long id;
        String type;
        final double lng;
        final double lat;
        final String zone;

        NetNode(long id, String type, double lng, double lat, String zone) {
            this.id = id;
            this.type = type;
            this.lng = lng;
            this.lat = lat;
            this.zone = zone;
        }

        public long id() {
            return id;
        }

        public String type() {
            return type;
        }

        public double lng() {
            return lng;
        }

        public double lat() {
            return lat;
        }

        public String zone() {
            return zone;
        }
    }

    /** 一条边；coords 按 source → target 排列，每项 {lng, lat}。 */
    public static final class NetEdge {
        final long id;
        final long source;
        final long target;
        final String type;
        final double lengthM;
        final Double slopePct;
        Double widthM;
        final String surface;
        final boolean tactile;
        Double kerbHeightCm;
        Boolean signal;
        Boolean audibleSignal;
        final List<double[]> coords;
        final String zone;
        /** 来源（ped_edge.origin）：OSM 画的路、GAP 补缺口的连接线、STATION 车站建模、MANUAL 人工核实后补的连接。 */
        String origin = "OSM";

        NetEdge(long id, long source, long target, String type, double lengthM, Double slopePct, Double widthM,
                String surface, boolean tactile, Double kerbHeightCm, Boolean signal, Boolean audibleSignal,
                List<double[]> coords, String zone) {
            this.id = id;
            this.source = source;
            this.target = target;
            this.type = type;
            this.lengthM = lengthM;
            this.slopePct = slopePct;
            this.widthM = widthM;
            this.surface = surface;
            this.tactile = tactile;
            this.kerbHeightCm = kerbHeightCm;
            this.signal = signal;
            this.audibleSignal = audibleSignal;
            this.coords = coords;
            this.zone = zone;
        }

        public long id() {
            return id;
        }

        public long source() {
            return source;
        }

        public long target() {
            return target;
        }

        public String type() {
            return type;
        }

        public double lengthM() {
            return lengthM;
        }

        public Double slopePct() {
            return slopePct;
        }

        public Double widthM() {
            return widthM;
        }

        public String surface() {
            return surface;
        }

        public boolean tactile() {
            return tactile;
        }

        public Double kerbHeightCm() {
            return kerbHeightCm;
        }

        public Boolean signal() {
            return signal;
        }

        public Boolean audibleSignal() {
            return audibleSignal;
        }

        public List<double[]> coords() {
            return coords;
        }

        public String zone() {
            return zone;
        }

        public String origin() {
            return origin;
        }

        /** 补缺口加的连接线。 */
        public boolean connector() {
            return "GAP".equals(origin);
        }
    }

    public record Zone(String code, String name, String wkt) {
    }

    public record Entrance(String station, String code, long nodeId, boolean hasElevator, String escalator,
                           boolean hasRamp, String verifiedAt) {
    }

    /** 人工封闭（edge_penalty.blocked），如停用的直梯。 */
    public record Closure(long edgeId, String note) {
    }

    final List<Zone> zones = new ArrayList<>();
    final Map<Long, NetNode> nodes = new LinkedHashMap<>();
    final Map<Long, NetEdge> edges = new LinkedHashMap<>();
    final List<Entrance> entrances = new ArrayList<>();
    final List<Closure> closures = new ArrayList<>();
    /** 构建过程中的说明（丢弃的碎片、找不到的出入口等），打印给人看。 */
    final List<String> notes = new ArrayList<>();

    public List<Zone> zones() {
        return zones;
    }

    public Collection<NetNode> nodes() {
        return nodes.values();
    }

    public NetNode node(long id) {
        return nodes.get(id);
    }

    public Collection<NetEdge> edges() {
        return edges.values();
    }

    public NetEdge edge(long id) {
        return edges.get(id);
    }

    public List<Entrance> entrances() {
        return entrances;
    }

    public List<Closure> closures() {
        return closures;
    }

    public List<String> notes() {
        return notes;
    }

    void addNode(NetNode n) {
        if (nodes.putIfAbsent(n.id, n) != null) {
            throw new IllegalStateException("节点编号重复：" + n.id);
        }
    }

    void addEdge(NetEdge e) {
        if (edges.putIfAbsent(e.id, e) != null) {
            throw new IllegalStateException("边编号重复：" + e.id);
        }
    }
}
