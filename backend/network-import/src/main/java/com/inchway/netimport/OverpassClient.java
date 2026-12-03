package com.inchway.netimport;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;

/**
 * 从 Overpass API 下载一个矩形范围内的道路、地铁出入口和电梯（OSM 数据，ODbL 许可）。
 * 请求里只有范围坐标，不带任何个人信息。
 */
public final class OverpassClient {

    public static final String DEFAULT_ENDPOINT = "https://overpass-api.de/api/interpreter";

    private final String endpoint;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build();

    public OverpassClient(String endpoint) {
        this.endpoint = endpoint;
    }

    /** Overpass 查询语句；bbox 顺序是 {西, 南, 东, 北}，Overpass 要的是 (南, 西, 北, 东)。 */
    static String query(double[] bbox) {
        String b = String.format(Locale.ROOT, "%.6f,%.6f,%.6f,%.6f", bbox[1], bbox[0], bbox[3], bbox[2]);
        return """
                [out:json][timeout:120];
                (
                  way["highway"](%1$s);
                  node["railway"="subway_entrance"](%1$s);
                  node["highway"="elevator"](%1$s);
                );
                (._;>;);
                out body qt;
                """.formatted(b);
    }

    /** 下载并存到 out，返回字节数。 */
    public long fetch(double[] bbox, Path out) throws IOException, InterruptedException {
        String body = "data=" + URLEncoder.encode(query(bbox), StandardCharsets.UTF_8);
        HttpRequest req = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(180))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("User-Agent", "inchway-network-import/0.1")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<Path> resp = http.send(req, HttpResponse.BodyHandlers.ofFile(out));
        if (resp.statusCode() != 200) {
            throw new IOException("Overpass 返回 HTTP " + resp.statusCode() + "，内容见 " + out);
        }
        return out.toFile().length();
    }
}
