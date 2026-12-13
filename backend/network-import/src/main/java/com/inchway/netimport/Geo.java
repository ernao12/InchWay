package com.inchway.netimport;

import java.util.List;
import java.util.Locale;

/** 试点规模（几公里内）的距离计算：球面距离和局部平面近似，误差远小于 1%。 */
public final class Geo {

    static final double EARTH_RADIUS_M = 6_371_008.8;

    private Geo() {
    }

    /** 两点间的球面距离（米）。 */
    public static double distanceM(double lng1, double lat1, double lng2, double lat2) {
        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double dp = p2 - p1;
        double dl = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(a)));
    }

    /** 折线长度（米），coords 每项是 {lng, lat}。 */
    public static double lengthM(List<double[]> coords) {
        double sum = 0;
        for (int i = 1; i < coords.size(); i++) {
            double[] a = coords.get(i - 1);
            double[] b = coords.get(i);
            sum += distanceM(a[0], a[1], b[0], b[1]);
        }
        return sum;
    }

    /** 点到线段的距离（米），以点所在纬度做局部平面近似。 */
    public static double pointToSegmentM(double px, double py, double ax, double ay, double bx, double by) {
        double kx = Math.cos(Math.toRadians(py)) * Math.PI / 180 * EARTH_RADIUS_M;
        double ky = Math.PI / 180 * EARTH_RADIUS_M;
        double x1 = (ax - px) * kx;
        double y1 = (ay - py) * ky;
        double x2 = (bx - px) * kx;
        double y2 = (by - py) * ky;
        double dx = x2 - x1;
        double dy = y2 - y1;
        double len2 = dx * dx + dy * dy;
        double t = len2 == 0 ? 0 : Math.max(0, Math.min(1, -(x1 * dx + y1 * dy) / len2));
        double cx = x1 + t * dx;
        double cy = y1 + t * dy;
        return Math.sqrt(cx * cx + cy * cy);
    }

    /** 点到折线的最短距离（米）。 */
    public static double pointToLineM(double px, double py, List<double[]> coords) {
        double best = Double.MAX_VALUE;
        for (int i = 1; i < coords.size(); i++) {
            double[] a = coords.get(i - 1);
            double[] b = coords.get(i);
            best = Math.min(best, pointToSegmentM(px, py, a[0], a[1], b[0], b[1]));
        }
        return best;
    }

    /** 纬度方向 1 米对应的度数。 */
    static double degLat(double meters) {
        return meters / (Math.PI / 180 * EARTH_RADIUS_M);
    }

    /** 某纬度上经度方向 1 米对应的度数。 */
    static double degLng(double meters, double lat) {
        return meters / (Math.cos(Math.toRadians(lat)) * Math.PI / 180 * EARTH_RADIUS_M);
    }

    /** 坐标格式化为 WKT 用的 "lng lat"，保留 7 位小数（约 1 厘米）。 */
    static String xy(double lng, double lat) {
        return String.format(Locale.ROOT, "%.7f %.7f", lng, lat);
    }

    /** 片区范围：矩形或圆形。 */
    public sealed interface Area permits Box, Circle {
        boolean contains(double lng, double lat);

        /** 外包矩形 {west, south, east, north}。 */
        double[] bbox();

        /** 边界多边形的 WKT（WGS-84）。 */
        String wkt();
    }

    public record Box(double west, double south, double east, double north) implements Area {
        public Box {
            if (west >= east || south >= north) {
                throw new IllegalArgumentException("矩形范围应为 [西, 南, 东, 北]");
            }
        }

        @Override
        public boolean contains(double lng, double lat) {
            return lng >= west && lng <= east && lat >= south && lat <= north;
        }

        @Override
        public double[] bbox() {
            return new double[] {west, south, east, north};
        }

        @Override
        public String wkt() {
            return "POLYGON((" + xy(west, south) + ", " + xy(east, south) + ", " + xy(east, north) + ", "
                    + xy(west, north) + ", " + xy(west, south) + "))";
        }
    }

    public record Circle(double lng, double lat, double radiusM) implements Area {
        private static final int VERTICES = 32;

        @Override
        public boolean contains(double x, double y) {
            return distanceM(lng, lat, x, y) <= radiusM;
        }

        @Override
        public double[] bbox() {
            double dy = degLat(radiusM);
            double dx = degLng(radiusM, lat);
            return new double[] {lng - dx, lat - dy, lng + dx, lat + dy};
        }

        @Override
        public String wkt() {
            StringBuilder sb = new StringBuilder("POLYGON((");
            double dy = degLat(radiusM);
            double dx = degLng(radiusM, lat);
            for (int i = 0; i <= VERTICES; i++) {
                double a = 2 * Math.PI * (i % VERTICES) / VERTICES;
                sb.append(i == 0 ? "" : ", ").append(xy(lng + dx * Math.cos(a), lat + dy * Math.sin(a)));
            }
            return sb.append("))").toString();
        }
    }
}
