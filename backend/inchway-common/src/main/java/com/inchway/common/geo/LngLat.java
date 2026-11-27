package com.inchway.common.geo;

/**
 * 经纬度（度）。坐标系由使用方说明，库里一律存 WGS-84（AGENTS.md 铁律 1）。
 *
 * @param lng 经度，[-180, 180]
 * @param lat 纬度，[-90, 90]
 */
public record LngLat(double lng, double lat) {

    public LngLat {
        if (Double.isNaN(lng) || lng < -180 || lng > 180) {
            throw new IllegalArgumentException("经度超出范围：" + lng);
        }
        if (Double.isNaN(lat) || lat < -90 || lat > 90) {
            throw new IllegalArgumentException("纬度超出范围：" + lat);
        }
    }
}
