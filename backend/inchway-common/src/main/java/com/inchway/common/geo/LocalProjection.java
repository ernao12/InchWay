package com.inchway.common.geo;

/**
 * 本地平面坐标系（规划 §4.7）：CGCS2000 3 度带高斯-克吕格投影，用于 DBSCAN 聚类等需要“米”的计算。
 *
 * <p>规划 v1.9 起不再事先指定城市：按数据（路网或轨迹）的中心经度自动选带；配置了 {@code LOCAL_SRID}
 * 时以配置为准。
 */
public final class LocalProjection {

    /** CGCS2000 3 度带的中央经线范围：75°E–135°E，对应 EPSG:4534–4554。 */
    static final int MIN_CENTRAL_MERIDIAN = 75;
    static final int MAX_CENTRAL_MERIDIAN = 135;

    private LocalProjection() {
    }

    /** EPSG = 4534 + (中央经线 − 75) / 3，中央经线 = 3 × round(经度 / 3)。 */
    public static int epsgForLongitude(double lng) {
        long centralMeridian = 3 * Math.round(lng / 3);
        if (centralMeridian < MIN_CENTRAL_MERIDIAN || centralMeridian > MAX_CENTRAL_MERIDIAN) {
            throw new IllegalArgumentException("经度 " + lng + " 不在 CGCS2000 3 度带范围（中央经线 75°E–135°E）内");
        }
        return (int) (4534 + (centralMeridian - MIN_CENTRAL_MERIDIAN) / 3);
    }

    /** 优先用配置的 SRID；没配置（null 或空白）时按中心经度计算。 */
    public static int resolve(String configuredSrid, double centerLng) {
        if (configuredSrid != null && !configuredSrid.isBlank()) {
            try {
                return Integer.parseInt(configuredSrid.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("LOCAL_SRID 不是整数：" + configuredSrid, e);
            }
        }
        return epsgForLongitude(centerLng);
    }
}
