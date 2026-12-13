import { request } from './http'
import type { DemoClockRequest, DemoClockView } from './types'

/** 演示时钟状态（所有管理端角色可看，页头角标用）。 */
export function fetchDemoClock(): Promise<DemoClockView> {
  return request<DemoClockView>({ url: '/admin/demo-clock' })
}

/** 调整演示时钟（运营、超级管理员；后端没启用演示时钟时返回参数错误）。 */
export function updateDemoClock(body: DemoClockRequest): Promise<DemoClockView> {
  return request<DemoClockView>({ method: 'POST', url: '/admin/demo-clock', data: body })
}
