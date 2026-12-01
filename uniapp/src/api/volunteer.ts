import { request } from './http'
import type { ApplicationView, NeedType } from './types'

/** 我的志愿者申请；没有申请过时为 null。 */
export function myApplication(): Promise<ApplicationView | null> {
  return request<ApplicationView | null>({ url: '/volunteers/me/application' })
}

/** 提交或修改申请（审核中可改，被驳回后可重新申请）。 */
export function applyVolunteer(skills: NeedType[], intro: string): Promise<ApplicationView> {
  return request<ApplicationView>({
    url: '/volunteers/me/application',
    method: 'POST',
    data: { skills, intro: intro.trim() || undefined },
  })
}
