package com.inchway.netimport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Overpass API 返回的 OSM 数据（JSON 格式）：节点和路线。坐标是 WGS-84。 */
public final class OsmData {

    /** OSM 节点。 */
    public record Node(long id, double lng, double lat, Map<String, String> tags) {
        public String tag(String key) {
            return tags.get(key);
        }
    }

    /** OSM 路线（way）：按顺序的节点编号。 */
    public record Way(long id, List<Long> nodes, Map<String, String> tags) {
        public String tag(String key) {
            return tags.get(key);
        }
    }

    private final Map<Long, Node> nodes = new HashMap<>();
    /** 按编号排序，保证同样的输入每次生成同样的路网。 */
    private final Map<Long, Way> ways = new TreeMap<>();
    private String timestamp;

    public static OsmData parse(InputStream in) throws IOException {
        JsonNode root = new ObjectMapper().readTree(in);
        OsmData data = new OsmData();
        data.timestamp = root.path("osm3s").path("timestamp_osm_base").asText(null);
        for (JsonNode e : root.path("elements")) {
            long id = e.path("id").asLong();
            Map<String, String> tags = tags(e.path("tags"));
            switch (e.path("type").asText()) {
                case "node" -> data.nodes.put(id, new Node(id, e.path("lon").asDouble(), e.path("lat").asDouble(), tags));
                case "way" -> {
                    List<Long> refs = new ArrayList<>();
                    e.path("nodes").forEach(n -> refs.add(n.asLong()));
                    data.ways.put(id, new Way(id, List.copyOf(refs), tags));
                }
                default -> {
                    // relation 等用不到
                }
            }
        }
        return data;
    }

    private static Map<String, String> tags(JsonNode t) {
        if (t.isMissingNode() || t.isEmpty()) {
            return Map.of();
        }
        Map<String, String> m = new LinkedHashMap<>();
        t.fields().forEachRemaining(f -> m.put(f.getKey(), f.getValue().asText()));
        return Collections.unmodifiableMap(m);
    }

    /** 把另一份数据合进来（两个片区的下载结果）；同编号以后来的为准。 */
    public void merge(OsmData other) {
        nodes.putAll(other.nodes);
        ways.putAll(other.ways);
        if (timestamp == null) {
            timestamp = other.timestamp;
        }
    }

    public Node node(long id) {
        return nodes.get(id);
    }

    public Iterable<Node> nodes() {
        return nodes.values();
    }

    /** 按编号从小到大。 */
    public Iterable<Way> ways() {
        return ways.values();
    }

    /** OSM 数据的时间戳（Overpass 返回的 timestamp_osm_base），没有时为 null。 */
    public String timestamp() {
        return timestamp;
    }

    // ---- 测试里手工造数据用 ----

    public OsmData add(Node n) {
        nodes.put(n.id(), n);
        return this;
    }

    public OsmData add(Way w) {
        ways.put(w.id(), w);
        return this;
    }
}
