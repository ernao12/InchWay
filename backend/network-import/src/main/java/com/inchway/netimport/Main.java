package com.inchway.netimport;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 试点路网导入命令行（在仓库根目录运行）：
 * <pre>
 * java -jar backend/network-import/target/network-import-0.1.0-SNAPSHOT.jar fetch   # 下载 OSM 数据（要联网）
 * java -jar backend/network-import/target/network-import-0.1.0-SNAPSHOT.jar build   # 生成迁移脚本和 GeoJSON
 * </pre>
 * 参数都有默认值，见 {@link #DEFAULTS}。
 */
public final class Main {

    static final Map<String, String> DEFAULTS = Map.of(
            "config", "data/pilot/zones.json",
            "stations", "data/pilot/stations.json",
            "osm-dir", "data/pilot/osm",
            "sql", "backend/inchway-server/src/main/resources/db/migration/R__pilot_network.sql",
            "geojson", "data/pilot/network.geojson",
            "endpoint", OverpassClient.DEFAULT_ENDPOINT);

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        // Git Bash 按 UTF-8 显示；Java 17 在 Windows 上默认按 GBK 输出，中文会乱码。PowerShell 里保持系统默认
        if (System.getenv("MSYSTEM") != null) {
            System.setOut(new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8));
        }
        if (args.length == 0 || !List.of("fetch", "build").contains(args[0])) {
            System.out.println("用法：fetch | build [--config …] [--stations …] [--osm-dir …] [--sql …] [--geojson …] [--zone 片区代码]");
            System.exit(2);
        }
        Map<String, String> opts = new HashMap<>(DEFAULTS);
        for (int i = 1; i + 1 < args.length; i += 2) {
            if (!args[i].startsWith("--")) {
                throw new IllegalArgumentException("参数应为 --名称 值：" + args[i]);
            }
            opts.put(args[i].substring(2), args[i + 1]);
        }
        try {
            if (args[0].equals("fetch")) {
                fetch(opts);
            } else {
                build(opts);
            }
        } catch (IllegalStateException | IllegalArgumentException e) {
            System.err.println("失败：" + e.getMessage());
            System.exit(1);
        }
    }

    static void fetch(Map<String, String> opts) throws IOException, InterruptedException {
        Config.Zones zones = Config.zones(Path.of(opts.get("config")));
        Path dir = Path.of(opts.get("osm-dir"));
        Files.createDirectories(dir);
        OverpassClient client = new OverpassClient(opts.get("endpoint"));
        for (Config.ZoneSpec z : zones.zones()) {
            if (opts.containsKey("zone") && !opts.get("zone").equals(z.code())) {
                continue;
            }
            Path out = dir.resolve(z.code() + ".json");
            long bytes = client.fetch(z.fetchBox(), out);
            System.out.printf("%s：下载 %.1f KB → %s%n", z.code(), bytes / 1024.0, out);
        }
    }

    static void build(Map<String, String> opts) throws IOException {
        Config.Zones zones = Config.zones(Path.of(opts.get("config")));
        Config.Stations stations = Config.stations(Path.of(opts.get("stations")));
        Path dir = Path.of(opts.get("osm-dir"));

        OsmData osm = new OsmData();
        for (Config.ZoneSpec z : zones.zones()) {
            Path file = dir.resolve(z.code() + ".json");
            if (!Files.exists(file)) {
                throw new IllegalStateException("缺少 " + file + "，先运行 fetch");
            }
            try (InputStream in = Files.newInputStream(file)) {
                osm.merge(OsmData.parse(in));
            }
        }

        Network net = new Network();
        NetworkBuilder nb = new NetworkBuilder(osm);
        StationBuilder sb = new StationBuilder(osm);
        List<String> sources = new ArrayList<>();
        List<String> trackReports = new ArrayList<>();
        for (int i = 0; i < zones.zones().size(); i++) {
            Config.ZoneSpec z = zones.zones().get(i);
            List<double[]> anchors = new ArrayList<>();
            for (Config.StationSpec st : stations.stations()) {
                if (z.code().equals(st.zone())) {
                    anchors.addAll(sb.entrancePositions(st));
                }
            }
            nb.buildZone(net, z, anchors);
            for (Config.StationSpec st : stations.stations()) {
                if (z.code().equals(st.zone())) {
                    sb.addStation(net, st, i);
                    if (st.sources() != null) {
                        st.sources().stream().filter(s -> !sources.contains(s)).forEach(sources::add);
                    }
                }
            }
            for (String t : z.trackFiles()) {
                Path p = Path.of(t);
                trackReports.add(Files.exists(p)
                        ? "%s 轨迹 %s：%s".formatted(z.code(), p.getFileName(), TrackCheck.check(TrackCheck.readGpx(p), net, z.code()))
                        : "%s 轨迹 %s：本机没有这个文件，跳过坐标系核对".formatted(z.code(), p.getFileName()));
            }
        }
        for (Config.StationSpec st : stations.stations()) {
            if (zones.zones().stream().noneMatch(z -> z.code().equals(st.zone()))) {
                throw new IllegalStateException(st.name() + " 所在片区 " + st.zone() + " 不在 zones.json 里");
            }
        }

        Path sql = Path.of(opts.get("sql"));
        Files.writeString(sql, SqlWriter.write(net, osm.timestamp(), sources), StandardCharsets.UTF_8);
        Path geojson = Path.of(opts.get("geojson"));
        Files.writeString(geojson, GeoJsonWriter.write(net), StandardCharsets.UTF_8);

        System.out.println(summary(net));
        trackReports.forEach(System.out::println);
        net.notes().forEach(n -> System.out.println("说明：" + n));
        System.out.println("已写出 " + sql + " 和 " + geojson);
    }

    static String summary(Network net) {
        StringBuilder sb = new StringBuilder();
        for (Network.Zone z : net.zones()) {
            List<Network.NetEdge> edges = net.edges().stream().filter(e -> z.code().equals(e.zone())).toList();
            long nodes = net.nodes().stream().filter(n -> z.code().equals(n.zone())).count();
            double km = edges.stream().mapToDouble(Network.NetEdge::lengthM).sum() / 1000;
            Map<String, Long> byType = edges.stream()
                    .collect(Collectors.groupingBy(Network.NetEdge::type, TreeMap::new, Collectors.counting()));
            sb.append("%s %s：%d 个节点、%d 条边、共 %.1f 公里；%s%n".formatted(z.code(), z.name(), nodes, edges.size(), km,
                    byType));
        }
        for (Network.Entrance m : net.entrances()) {
            sb.append("%s %s 口：节点 %d，直梯 %s，扶梯 %s，坡道 %s%n".formatted(m.station(), m.code(), m.nodeId(),
                    m.hasElevator() ? "有" : "无", m.escalator(), m.hasRamp() ? "有" : "无"));
        }
        net.closures().forEach(c -> sb.append("人工封闭：边 %d（%s），%s%n".formatted(c.edgeId(),
                net.edge(c.edgeId()) == null ? "?" : net.edge(c.edgeId()).type(), c.note())));
        return sb.toString().stripTrailing();
    }
}
