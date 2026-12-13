import { request } from './http'
import type { Crs, EventExtent, EventTimeline, MapEvent } from './types'

/** 地图可视范围（按 crs 声明的坐标系）。 */
export interface Bbox {
  west: number
  south: number
  east: number
  north: number
}

/** 可视范围内的活事件（生效和待确认），后端最多返回 1000 条。 */
export function fetchEventsInViewport(bbox: Bbox, crs: Crs, signal?: AbortSignal): Promise<MapEvent[]> {
  const value = [bbox.west, bbox.south, bbox.east, bbox.north].map((v) => v.toFixed(6)).join(',')
  return request<MapEvent[]>({ url: '/admin/events', params: { bbox: value, crs }, signal })
}

/** 全部活事件的外包框；没有活事件时为 null。 */
export function fetchEventExtent(crs: Crs): Promise<EventExtent | null> {
  return request<EventExtent | null>({ url: '/admin/events/extent', params: { crs } })
}

/** 事件可信度时间线：P(t) 曲线、阈值、证据（FR-W04）。 */
export function fetchEventTimeline(id: number, crs: Crs): Promise<EventTimeline> {
  return request<EventTimeline>({ url: `/admin/events/${id}/timeline`, params: { crs } })
}
