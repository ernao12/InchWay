/**
 * 底图（高德 Key 到位前用 OpenStreetMap）。OSM 瓦片是 WGS-84 坐标，所以请求后端时声明 crs=WGS84；
 * 换高德底图后改成 GCJ02，坐标转换由后端在 API 边界完成，前端不做换算。
 */
export const MAP_CRS = 'WGS84' as const
export const TILE_URL = 'https://tile.openstreetmap.org/{z}/{x}/{y}.png'
export const TILE_ATTRIBUTION =
  '&copy; <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener">OpenStreetMap</a> contributors'
/** 与后端一致：可视范围的经纬度跨度都不能超过 1 度。 */
export const MAX_SPAN_DEG = 1
/** 没有活事件、也没有上次的视野时的默认视野：北京市中心（公开示例点，与试点无关）。 */
export const FALLBACK_VIEW = { lat: 39.915, lng: 116.404, zoom: 13 }
