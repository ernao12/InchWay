import { request } from './http'
import type { HelpView, NearbyHelpView, PresenceView } from './types'

/** 志愿者模式（FR-U08）：坐标一律按 WGS84 上报（uni.getLocation 取 wgs84）。 */
const CRS = 'WGS84'

export interface Fix {
  lng: number
  lat: number
}

/** 上线 / 心跳：每 10 秒一次，60 秒没有心跳后端就当下线。 */
export function goOnline(fix: Fix): Promise<PresenceView> {
  return request<PresenceView>({ url: '/volunteers/me/online', method: 'POST', data: { ...fix, crs: CRS } })
}

export function goOffline(): Promise<PresenceView> {
  return request<PresenceView>({ url: '/volunteers/me/offline', method: 'POST' })
}

export function presence(): Promise<PresenceView> {
  return request<PresenceView>({ url: '/volunteers/me/presence' })
}

/** 半径覆盖到自己的、正在广播的求助（推送断线时轮询）。 */
export function nearbyHelps(fix: Fix): Promise<NearbyHelpView[]> {
  return request<NearbyHelpView[]>({ url: '/help-requests/nearby', data: { ...fix, crs: CRS } })
}

/** 我进行中的求助（重新打开页面时恢复）；没有时为 null。 */
export function currentHelp(): Promise<HelpView | null> {
  return request<HelpView | null>({ url: `/help-requests/current?crs=${CRS}` })
}

export function acceptHelp(id: number): Promise<HelpView> {
  return request<HelpView>({ url: `/help-requests/${id}/accept?crs=${CRS}`, method: 'POST' })
}

/** 服务中共享位置（每 5 秒），相距 15 米以内后端自动判定到达。 */
export function shareLocation(id: number, fix: Fix): Promise<HelpView> {
  return request<HelpView>({ url: `/help-requests/${id}/location`, method: 'POST', data: { ...fix, crs: CRS } })
}

export function arriveHelp(id: number): Promise<HelpView> {
  return request<HelpView>({ url: `/help-requests/${id}/arrive?crs=${CRS}`, method: 'POST' })
}

export function finishHelp(id: number): Promise<HelpView> {
  return request<HelpView>({ url: `/help-requests/${id}/finish?crs=${CRS}`, method: 'POST' })
}

export function cancelHelp(id: number): Promise<HelpView> {
  return request<HelpView>({ url: `/help-requests/${id}/cancel?crs=${CRS}`, method: 'POST' })
}
