import { request } from './http'
import type { ComplianceRow, Crs, HexView, KpiView, RecurrentPoint, TrendDay, TypeCount } from './types'
import type { Bbox } from './admin'

/** 统计看板（FR-W06）。days 是统计窗口；工单类指标处置单位账号只统计本单位（后端按登录账号判断）。 */
export function fetchKpi(days: number): Promise<KpiView> {
  return request<KpiView>({ url: '/admin/stats/kpi', params: { days } })
}

export function fetchTrend(days: number): Promise<TrendDay[]> {
  return request<TrendDay[]>({ url: '/admin/stats/trend', params: { days } })
}

export function fetchTypeCounts(days: number): Promise<TypeCount[]> {
  return request<TypeCount[]>({ url: '/admin/stats/types', params: { days } })
}

export function fetchCompliance(days: number): Promise<ComplianceRow[]> {
  return request<ComplianceRow[]>({ url: '/admin/stats/compliance', params: { days } })
}

export function fetchRecurrent(limit: number, crs: Crs): Promise<RecurrentPoint[]> {
  return request<RecurrentPoint[]>({ url: '/admin/stats/recurrent', params: { limit, crs } })
}

/** 蜂窝聚合；signal 用来取消地图拖动过程中过期的请求。 */
export function fetchHex(bbox: Bbox, sizeM: number, crs: Crs, signal?: AbortSignal): Promise<HexView> {
  return request<HexView>({
    url: '/admin/stats/hex',
    params: { bbox: [bbox.west, bbox.south, bbox.east, bbox.north].map((v) => v.toFixed(6)).join(','), sizeM, crs },
    signal,
  })
}
