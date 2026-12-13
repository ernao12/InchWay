/**
 * 界面上用的几何小工具：只量距离、算框选范围，两点在同一个坐标系里就行，不做坐标换算（铁律 1：换算只在后端的接口边界做）。
 */

export interface Point {
  lng: number
  lat: number
}

const EARTH_RADIUS_M = 6371008.8
const toRad = (deg: number): number => (deg * Math.PI) / 180

/** 两点间的球面距离（米）。 */
export function distanceMeters(a: Point, b: Point): number {
  const dLat = toRad(b.lat - a.lat)
  const dLng = toRad(b.lng - a.lng)
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(toRad(a.lat)) * Math.cos(toRad(b.lat)) * Math.sin(dLng / 2) ** 2
  return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(h)))
}

/** 以 p 为中心、四周各留 meters 米的框选范围 [西, 南, 东, 北]，给地图的 focusBox 用。 */
export function boxAround(p: Point, meters: number): number[] {
  const dLat = meters / 110_574
  const dLng = meters / (111_320 * Math.cos(toRad(p.lat)))
  return [p.lng - dLng, p.lat - dLat, p.lng + dLng, p.lat + dLat]
}
