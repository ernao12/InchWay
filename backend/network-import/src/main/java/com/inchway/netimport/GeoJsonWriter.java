package com.inchway.netimport;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 输出 GeoJSON（data/pilot/network.geojson），方便在 QGIS、geojson.io 里目视检查。
 * 一行一个要素，重新生成时 git diff 能看出哪些边变了。
 */
public final class GeoJsonWriter {

    private static final ObjectMapper JSON = new ObjectMapper();

    private GeoJsonWriter() {
    }

    public static String write(Network net) {
        List<String> features = new ArrayList<>();
        net.edges().stream().sorted(Comparator.comparingLong(Network.NetEdge::id)).forEach(e -> {
            ObjectNode f = feature("LineString");
            ArrayNode coords = ((ObjectNode) f.get("geometry")).putArray("coordinates");
            e.coords().forEach(c -> coords.addArray().add(round(c[0])).add(round(c[1])));
            ObjectNode p = f.putObject("properties");
            p.put("id", e.id()).put("zone", e.zone()).put("type", e.type()).put("lengthM", round2(e.lengthM()));
            putIfNotNull(p, "slopePct", e.slopePct());
            putIfNotNull(p, "widthM", e.widthM());
            if (e.surface() != null) {
                p.put("surface", e.surface());
            }
            if (e.tactile()) {
                p.put("tactile", true);
            }
            putIfNotNull(p, "kerbHeightCm", e.kerbHeightCm());
            if (e.signal() != null) {
                p.put("signal", e.signal());
            }
            if (e.audibleSignal() != null) {
                p.put("audibleSignal", e.audibleSignal());
            }
            if (e.connector()) {
                p.put("connector", true);
            }
            features.add(f.toString());
        });
        net.nodes().stream().filter(n -> !"JUNCTION".equals(n.type()))
                .sorted(Comparator.comparingLong(Network.NetNode::id)).forEach(n -> {
                    ObjectNode f = feature("Point");
                    ((ObjectNode) f.get("geometry")).putArray("coordinates").add(round(n.lng())).add(round(n.lat()));
                    f.putObject("properties").put("id", n.id()).put("zone", n.zone()).put("type", n.type());
                    features.add(f.toString());
                });
        return "{\"type\":\"FeatureCollection\",\"features\":[\n" + String.join(",\n", features) + "\n]}\n";
    }

    private static ObjectNode feature(String geometryType) {
        ObjectNode f = JSON.createObjectNode();
        f.put("type", "Feature");
        f.putObject("geometry").put("type", geometryType);
        return f;
    }

    private static void putIfNotNull(ObjectNode p, String key, Double v) {
        if (v != null) {
            p.put(key, round2(v));
        }
    }

    private static double round(double v) {
        return Math.round(v * 1e7) / 1e7;
    }

    private static double round2(double v) {
        return Math.round(v * 100) / 100.0;
    }
}
