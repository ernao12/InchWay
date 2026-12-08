import { request } from './http'
import type { EventDetail, FeedbackResult, NearbyEvent } from './types'

/**
 * 附近障碍和“还在吗？”的接口（FR-U05、FR-U06）。坐标一律用 GCJ-02：两端的地图和定位都是 GCJ-02，
 * 换算由后端在接口边界完成（铁律 1）。
 */
export const EVENT_CRS = 'GCJ02'

/** 附近的生效和待确认事件，按距离由近到远；radius 最大 2000 米。 */
export function nearbyEvents(lng: number, lat: number, radius: number): Promise<NearbyEvent[]> {
  return request<NearbyEvent[]>({ url: '/events/nearby', data: { lng, lat, radius: Math.round(radius), crs: EVENT_CRS } })
}

export function getEvent(id: number): Promise<EventDetail> {
  return request<EventDetail>({ url: `/events/${id}`, data: { crs: EVENT_CRS } })
}

/** “还在”或“没了”。位置只用来让后端核对你是否在附近，后端不保存。 */
export function sendFeedback(id: number, stillThere: boolean, at: { lng: number; lat: number }): Promise<FeedbackResult> {
  return request<FeedbackResult>({
    url: `/events/${id}/feedback`,
    method: 'POST',
    data: { stillThere, lng: at.lng, lat: at.lat, crs: EVENT_CRS },
  })
}
