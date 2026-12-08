import { request } from './http'
import type { PilotZoneView, PlaceSuggestion, PlanRequest, RoutePlan, StationView } from './types'

/**
 * 路线页的接口。坐标一律用 GCJ-02：小程序地图（腾讯）和 H5 地图（高德）都是 GCJ-02，
 * 换算由后端在接口边界完成（铁律 1）。
 */
export const ROUTE_CRS = 'GCJ02'

export function planRoute(body: Omit<PlanRequest, 'crs'>): Promise<RoutePlan> {
  return request<RoutePlan>({ url: '/routes/plan', method: 'POST', data: { ...body, crs: ROUTE_CRS, compare: true } })
}

export function fetchStations(): Promise<StationView[]> {
  return request<StationView[]>({ url: '/routes/stations', data: { crs: ROUTE_CRS } })
}

export function fetchZones(): Promise<PilotZoneView[]> {
  return request<PilotZoneView[]>({ url: '/routes/zones', data: { crs: ROUTE_CRS } })
}

/** 按名称搜地点（后端调高德 Web服务）；near 给了时优先返回附近的结果。 */
export function suggestPlaces(keyword: string, near?: { lng: number; lat: number }): Promise<PlaceSuggestion[]> {
  return request<PlaceSuggestion[]>({
    url: '/places/suggest',
    data: { keyword, crs: ROUTE_CRS, ...(near ? { lng: near.lng, lat: near.lat } : {}) },
  })
}
