package com.inchway.common.geo;

import java.util.Locale;

/**
 * 客户端声明的坐标系（接口参数 {@code crs}，规划 §4.6、§4.7）。
 */
public enum Crs {
    /** GPS 原始坐标，数据库存储用。 */
    WGS84,
    /** 国测局坐标（“火星坐标”），高德地图、微信小程序地图组件使用。接口默认值。 */
    GCJ02;

    /** 解析接口参数，不区分大小写；为空时返回默认的 GCJ02。 */
    public static Crs parse(String value) {
        if (value == null || value.isBlank()) {
            return GCJ02;
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT).replace("-", ""));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("不支持的坐标系：" + value + "（只支持 GCJ02、WGS84）", e);
        }
    }
}
