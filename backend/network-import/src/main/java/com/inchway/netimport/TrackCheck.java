package com.inchway.netimport;

import com.inchway.common.geo.CoordTransformer;
import com.inchway.common.geo.LngLat;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 核对队员回传的 GPX 轨迹用的是哪个坐标系（铁律 1 的常见坑：国内地图 App 导出的可能是 GCJ-02）。
 * 分别按“轨迹是 WGS-84”和“轨迹是 GCJ-02”算轨迹点到路网的平均距离，明显更近的那个就是。
 * 只输出距离和结论，不输出轨迹坐标。
 */
public final class TrackCheck {

    public record Result(int points, double meanIfWgs84M, double meanIfGcj02M, String verdict) {
        @Override
        public String toString() {
            return "%d 个轨迹点；按 WGS-84 算平均离路网 %.1f 米，按 GCJ-02 算 %.1f 米 → %s"
                    .formatted(points, meanIfWgs84M, meanIfGcj02M, verdict);
        }
    }

    private static final Pattern TRKPT = Pattern.compile("<trkpt\\b([^>]*)>");
    private static final Pattern LAT = Pattern.compile("\\blat=\"([-0-9.]+)\"");
    private static final Pattern LON = Pattern.compile("\\blon=\"([-0-9.]+)\"");

    private TrackCheck() {
    }

    /** 读 GPX 的轨迹点，每项 {lng, lat}。 */
    public static List<double[]> readGpx(Path file) throws IOException {
        return parseGpx(Files.readString(file, StandardCharsets.UTF_8));
    }

    static List<double[]> parseGpx(String xml) {
        List<double[]> pts = new ArrayList<>();
        Matcher m = TRKPT.matcher(xml);
        while (m.find()) {
            Matcher la = LAT.matcher(m.group(1));
            Matcher lo = LON.matcher(m.group(1));
            if (la.find() && lo.find()) {
                pts.add(new double[] {Double.parseDouble(lo.group(1)), Double.parseDouble(la.group(1))});
            }
        }
        return pts;
    }

    public static Result check(List<double[]> track, Network net, String zone) {
        List<double[]> asGcj = track.stream().map(p -> {
            LngLat w = CoordTransformer.gcj02ToWgs84(new LngLat(p[0], p[1]));
            return new double[] {w.lng(), w.lat()};
        }).toList();
        double wgs = meanDistance(track, net, zone);
        double gcj = meanDistance(asGcj, net, zone);
        String verdict;
        if (wgs <= gcj * 0.5) {
            verdict = "WGS-84";
        } else if (gcj <= wgs * 0.5) {
            verdict = "GCJ-02（导入前要先转换）";
        } else {
            verdict = "分不清，需要人工核对";
        }
        return new Result(track.size(), wgs, gcj, verdict);
    }

    static double meanDistance(List<double[]> pts, Network net, String zone) {
        List<Network.NetEdge> edges = net.edges().stream().filter(e -> zone.equals(e.zone())).toList();
        if (pts.isEmpty() || edges.isEmpty()) {
            return Double.NaN;
        }
        double sum = 0;
        for (double[] p : pts) {
            double best = Double.MAX_VALUE;
            for (Network.NetEdge e : edges) {
                best = Math.min(best, Geo.pointToLineM(p[0], p[1], e.coords()));
            }
            sum += best;
        }
        return sum / pts.size();
    }
}
