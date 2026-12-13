package com.inchway.common.geo;

import java.util.Objects;

/**
 * WGS-84 与 GCJ-02 互转（AGENTS.md 铁律 1：转换只在 API 边界通过本类完成）。
 *
 * <p>GCJ-02 的正向偏移公式是公开算法（克拉索夫斯基椭球参数）；反向没有解析解，用迭代逼近，
 * 误差小于 1e-9 度（约 0.1 毫米）。中国境外的坐标不做偏移，原样返回。
 */
public final class CoordTransformer {

    private static final double A = 6378245.0;
    private static final double EE = 0.00669342162296594323;
    private static final double PI = Math.PI;

    private static final double INVERSE_TOLERANCE_DEG = 1e-9;
    private static final int INVERSE_MAX_ITERATIONS = 30;

    private CoordTransformer() {
    }

    /** 把客户端坐标转成入库用的 WGS-84。 */
    public static LngLat toWgs84(LngLat p, Crs from) {
        Objects.requireNonNull(from, "crs");
        return from == Crs.WGS84 ? p : gcj02ToWgs84(p);
    }

    /** 把库里的 WGS-84 转成客户端声明的坐标系。 */
    public static LngLat fromWgs84(LngLat p, Crs to) {
        Objects.requireNonNull(to, "crs");
        return to == Crs.WGS84 ? p : wgs84ToGcj02(p);
    }

    public static LngLat wgs84ToGcj02(LngLat p) {
        Objects.requireNonNull(p, "point");
        if (outOfChina(p)) {
            return p;
        }
        double[] d = offset(p.lng(), p.lat());
        return new LngLat(p.lng() + d[0], p.lat() + d[1]);
    }

    /** 迭代求解：找 w 使 wgs84ToGcj02(w) 等于输入点。 */
    public static LngLat gcj02ToWgs84(LngLat p) {
        Objects.requireNonNull(p, "point");
        if (outOfChina(p)) {
            return p;
        }
        double lng = p.lng();
        double lat = p.lat();
        for (int i = 0; i < INVERSE_MAX_ITERATIONS; i++) {
            double[] d = offset(lng, lat);
            double errLng = lng + d[0] - p.lng();
            double errLat = lat + d[1] - p.lat();
            lng -= errLng;
            lat -= errLat;
            if (Math.abs(errLng) < INVERSE_TOLERANCE_DEG && Math.abs(errLat) < INVERSE_TOLERANCE_DEG) {
                break;
            }
        }
        return new LngLat(lng, lat);
    }

    /** 粗略的中国范围判断（GCJ-02 只在这个范围内偏移）。 */
    public static boolean outOfChina(LngLat p) {
        return p.lng() < 72.004 || p.lng() > 137.8347 || p.lat() < 0.8293 || p.lat() > 55.8271;
    }

    /** 返回 WGS-84 点 (lng, lat) 处的 GCJ-02 偏移量 {Δlng, Δlat}（度）。 */
    private static double[] offset(double lng, double lat) {
        double dLat = transformLat(lng - 105.0, lat - 35.0);
        double dLng = transformLng(lng - 105.0, lat - 35.0);
        double radLat = lat / 180.0 * PI;
        double magic = Math.sin(radLat);
        magic = 1 - EE * magic * magic;
        double sqrtMagic = Math.sqrt(magic);
        dLat = (dLat * 180.0) / ((A * (1 - EE)) / (magic * sqrtMagic) * PI);
        dLng = (dLng * 180.0) / (A / sqrtMagic * Math.cos(radLat) * PI);
        return new double[] {dLng, dLat};
    }

    private static double transformLat(double x, double y) {
        double ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * PI) + 20.0 * Math.sin(2.0 * x * PI)) * 2.0 / 3.0;
        ret += (20.0 * Math.sin(y * PI) + 40.0 * Math.sin(y / 3.0 * PI)) * 2.0 / 3.0;
        ret += (160.0 * Math.sin(y / 12.0 * PI) + 320 * Math.sin(y * PI / 30.0)) * 2.0 / 3.0;
        return ret;
    }

    private static double transformLng(double x, double y) {
        double ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * PI) + 20.0 * Math.sin(2.0 * x * PI)) * 2.0 / 3.0;
        ret += (20.0 * Math.sin(x * PI) + 40.0 * Math.sin(x / 3.0 * PI)) * 2.0 / 3.0;
        ret += (150.0 * Math.sin(x / 12.0 * PI) + 300.0 * Math.sin(x / 30.0 * PI)) * 2.0 / 3.0;
        return ret;
    }
}
