package com.inchway.netimport;

import com.inchway.netimport.Network.NetEdge;
import com.inchway.netimport.Network.NetNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * 输出 Flyway 可重复迁移脚本（R__pilot_network.sql）：先删掉上一版的试点路网（zone 不为空的行），再整体插入。
 * 输出只取决于输入（不写生成时间），同样的数据重新生成，脚本不变，Flyway 也就不会重跑。
 */
public final class SqlWriter {

    private static final int CHUNK = 500;

    private SqlWriter() {
    }

    public static String write(Network net, String osmTimestamp, List<String> sources) {
        StringBuilder sb = new StringBuilder();
        sb.append("-- 试点路网：network-import 自动生成，不要手改。重新生成的方法见 data/pilot/README.md。\n");
        sb.append("-- 路网数据 © OpenStreetMap contributors，ODbL 1.0 许可；OSM 数据时间 ")
                .append(osmTimestamp == null ? "未知" : osmTimestamp).append("。\n");
        if (!sources.isEmpty()) {
            sb.append("-- 地铁站出入口设施来自公开信息：").append(String.join("；", sources)).append("。\n");
        }
        for (Network.Zone z : net.zones()) {
            long nodes = net.nodes().stream().filter(n -> z.code().equals(n.zone())).count();
            long edges = net.edges().stream().filter(e -> z.code().equals(e.zone())).count();
            sb.append("-- 片区 %s %s：%d 个节点、%d 条边。\n".formatted(z.code(), z.name(), nodes, edges));
        }
        sb.append('\n');
        sb.append("DELETE FROM edge_penalty WHERE edge_id IN (SELECT id FROM ped_edge WHERE zone IS NOT NULL);\n");
        sb.append("DELETE FROM metro_entrance WHERE node_id IN (SELECT id FROM ped_node WHERE zone IS NOT NULL);\n");
        sb.append("DELETE FROM ped_edge WHERE zone IS NOT NULL;\n");
        sb.append("DELETE FROM ped_node WHERE zone IS NOT NULL;\n");
        sb.append("DELETE FROM pilot_zone;\n\n");

        insert(sb, "pilot_zone (code, name, geom)", net.zones(),
                z -> "(%s, %s, ST_GeomFromText(%s, 4326))".formatted(str(z.code()), str(z.name()), str(z.wkt())));

        List<NetNode> nodes = new ArrayList<>(net.nodes());
        nodes.sort(Comparator.comparingLong(NetNode::id));
        insert(sb, "ped_node (id, node_type, zone, geom)", nodes,
                n -> "(%d, %s, %s, ST_SetSRID(ST_MakePoint(%s), 4326))".formatted(n.id(), str(n.type()), str(n.zone()),
                        Geo.xy(n.lng(), n.lat()).replace(' ', ',')));

        List<NetEdge> edges = new ArrayList<>(net.edges());
        edges.sort(Comparator.comparingLong(NetEdge::id));
        insert(sb, "ped_edge (id, source, target, edge_type, length_m, slope_pct, width_m, surface, tactile, "
                        + "kerb_height_cm, signal, audible_signal, zone, origin, geom)", edges,
                e -> "(%d, %d, %d, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, ST_GeomFromText(%s, 4326))".formatted(
                        e.id(), e.source(), e.target(), str(e.type()), num(e.lengthM()),
                        num(e.slopePct() == null ? 0.0 : e.slopePct()), num(e.widthM()), str(e.surface()),
                        bool(e.tactile()), num(e.kerbHeightCm()), bool(e.signal()), bool(e.audibleSignal()),
                        str(e.zone()), str(e.origin()), str(lineWkt(e.coords()))));

        List<Network.Entrance> entrances = new ArrayList<>(net.entrances());
        entrances.sort(Comparator.comparing(Network.Entrance::station).thenComparing(Network.Entrance::code));
        insert(sb, "metro_entrance (station_name, entrance_code, node_id, has_elevator, escalator, has_ramp, source, "
                        + "verified_at)", entrances,
                m -> "(%s, %s, %d, %s, %s, %s, 'MANUAL', %s)".formatted(str(m.station()), str(m.code()), m.nodeId(),
                        bool(m.hasElevator()), str(m.escalator()), bool(m.hasRamp()),
                        m.verifiedAt() == null ? "NULL" : "TIMESTAMPTZ " + str(m.verifiedAt() + "T00:00:00+08:00")));

        List<String[]> penalties = new ArrayList<>();
        net.closures().stream().sorted(Comparator.comparingLong(Network.Closure::edgeId)).forEach(c -> {
            for (String p : Network.PROFILES) {
                penalties.add(new String[] {String.valueOf(c.edgeId()), p, c.note()});
            }
        });
        insert(sb, "edge_penalty (edge_id, profile, factor, blocked, note)", penalties,
                p -> "(%s, %s, 1, TRUE, %s)".formatted(p[0], str(p[1]), str(p[2])));

        sb.append("-- 事件吸附的边如果在新路网里没有了，清掉吸附（有新证据时会重新吸附）\n");
        sb.append("UPDATE obstacle_event o SET edge_id = NULL\n");
        sb.append("WHERE o.edge_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM ped_edge e WHERE e.id = o.edge_id);\n");
        return sb.toString();
    }

    private static <T> void insert(StringBuilder sb, String head, List<T> rows, Function<T, String> row) {
        for (int i = 0; i < rows.size(); i += CHUNK) {
            sb.append("INSERT INTO ").append(head).append(" VALUES\n");
            List<T> part = rows.subList(i, Math.min(rows.size(), i + CHUNK));
            for (int j = 0; j < part.size(); j++) {
                sb.append("  ").append(row.apply(part.get(j))).append(j == part.size() - 1 ? ";\n" : ",\n");
            }
            sb.append('\n');
        }
    }

    static String lineWkt(List<double[]> coords) {
        StringBuilder sb = new StringBuilder("LINESTRING(");
        for (int i = 0; i < coords.size(); i++) {
            sb.append(i == 0 ? "" : ", ").append(Geo.xy(coords.get(i)[0], coords.get(i)[1]));
        }
        return sb.append(')').toString();
    }

    static String str(String s) {
        return s == null ? "NULL" : "'" + s.replace("'", "''") + "'";
    }

    static String num(Double d) {
        return d == null ? "NULL" : String.format(Locale.ROOT, "%.2f", d);
    }

    static String bool(Boolean b) {
        return b == null ? "NULL" : b ? "TRUE" : "FALSE";
    }
}
