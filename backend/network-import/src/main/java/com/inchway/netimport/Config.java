package com.inchway.netimport;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** 导入配置：data/pilot/zones.json（片区）和 data/pilot/stations.json（地铁站出入口设施）。 */
public final class Config {

    private Config() {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Zones(List<ZoneSpec> zones) {
    }

    /**
     * 一个片区。范围二选一：bbox = [西, 南, 东, 北]，或 center = [经度, 纬度] + radiusM。
     *
     * @param fetchBbox    下载范围，不写时等于片区的外包矩形（轨迹坐标系没确认时可以下载得大一些）
     * @param allowPrivate 是否收录 access=private 的道路（校园内部道路常这样标）
     * @param tracks       用来核对坐标系的 GPX 轨迹（本地文件，不入库）
     * @param excludeWays  人工排除的 OSM 路线编号
     * @param gapM         相距多少米以内、没连上的路用连接线连起来；不写为 25，写 0 不补
     * @param links        人工核实后补的连接（如 OSM 里没画的人行横道），两端各接到 30 米内最近的路线节点
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ZoneSpec(String code, String name, double[] bbox, double[] fetchBbox, double[] center,
                           Double radiusM, boolean allowPrivate, List<String> tracks, List<Long> excludeWays,
                           Double gapM, List<LinkSpec> links) {

        public Geo.Area area() {
            if (bbox != null) {
                return new Geo.Box(bbox[0], bbox[1], bbox[2], bbox[3]);
            }
            if (center != null && radiusM != null) {
                return new Geo.Circle(center[0], center[1], radiusM);
            }
            throw new IllegalArgumentException("片区 " + code + " 要写 bbox，或者 center + radiusM");
        }

        public double[] fetchBox() {
            return fetchBbox != null ? fetchBbox : area().bbox();
        }

        public List<Long> excluded() {
            return excludeWays == null ? List.of() : excludeWays;
        }

        public List<String> trackFiles() {
            return tracks == null ? List.of() : tracks;
        }

        public List<LinkSpec> manualLinks() {
            return links == null ? List.of() : links;
        }
    }

    /**
     * 人工核实后补的一条连接。几何取两端吸附到的 OSM 节点之间的直线，不照着别家地图描画。
     *
     * @param from   起点 [经度, 纬度]（WGS-84）
     * @param to     终点 [经度, 纬度]（WGS-84）
     * @param type   边类型，不写为 CROSSING（人行横道）
     * @param signal 过街有没有信号灯；不清楚时不写
     * @param note   核实依据，如“卫星图可见斑马线（2026-12-02）”
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LinkSpec(double[] from, double[] to, String type, Boolean signal, String note) {
        public String typeOrDefault() {
            return type == null ? "CROSSING" : type;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Stations(List<StationSpec> stations) {
    }

    /**
     * 地铁站。
     *
     * @param hall       站厅位置 [经度, 纬度]（路由的终点）
     * @param verifiedAt 核对公开信息的日期，写进 metro_entrance.verified_at
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record StationSpec(String name, String zone, double[] hall, String verifiedAt, List<String> sources,
                              List<EntranceSpec> entrances) {
    }

    /**
     * 出入口。位置默认取 OSM 里 ref 等于编号的 railway=subway_entrance，OSM 没有时用 at 手工给。
     *
     * @param elevatorInService 直梯是否在用；不写按在用算。停用的直梯照样建边，再人工封闭并写明原因
     * @param escalator         以进站方向为准：UP、DOWN、BOTH、NONE（不清楚时写 NONE）
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EntranceSpec(String code, boolean elevator, Boolean elevatorInService, boolean ramp,
                               String escalator, double[] at, String note) {

        public boolean elevatorWorking() {
            return elevator && !Boolean.FALSE.equals(elevatorInService);
        }

        public String escalatorOrNone() {
            return escalator == null ? "NONE" : escalator;
        }
    }

    public static Zones zones(Path file) throws IOException {
        return new ObjectMapper().readValue(file.toFile(), Zones.class);
    }

    public static Stations stations(Path file) throws IOException {
        return new ObjectMapper().readValue(file.toFile(), Stations.class);
    }
}
