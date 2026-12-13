package com.inchway.server.web;

import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.geo.CoordTransformer;
import com.inchway.common.geo.Crs;
import com.inchway.common.geo.LngLat;

/**
 * 地图可视范围参数 {@code bbox=minLng,minLat,maxLng,maxLat}（按请求的 crs 声明的坐标系）。
 * 经纬度跨度都不能超过 1 度，防止一次查全城。
 *
 * @param minLng 西
 * @param minLat 南
 * @param maxLng 东
 * @param maxLat 北
 */
public record BboxParam(double minLng, double minLat, double maxLng, double maxLat) {

    public static BboxParam parse(String bbox) {
        String[] parts = bbox.split(",");
        if (parts.length != 4) {
            throw new BizException(ErrorCode.PARAM_INVALID, "bbox 格式为 minLng,minLat,maxLng,maxLat");
        }
        double[] v = new double[4];
        try {
            for (int i = 0; i < 4; i++) {
                v[i] = Double.parseDouble(parts[i].trim());
            }
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, "bbox 里有不是数字的值", e);
        }
        if (Math.abs(v[2] - v[0]) > 1 || Math.abs(v[3] - v[1]) > 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "可视范围太大（经纬度跨度都不能超过 1 度），请放大地图");
        }
        return new BboxParam(v[0], v[1], v[2], v[3]);
    }

    /** 转成 WGS-84（入库坐标系），并保证 min ≤ max。 */
    public BboxParam toWgs84(Crs crs) {
        LngLat sw = CoordTransformer.toWgs84(new LngLat(minLng, minLat), crs);
        LngLat ne = CoordTransformer.toWgs84(new LngLat(maxLng, maxLat), crs);
        return new BboxParam(Math.min(sw.lng(), ne.lng()), Math.min(sw.lat(), ne.lat()),
                Math.max(sw.lng(), ne.lng()), Math.max(sw.lat(), ne.lat()));
    }
}
