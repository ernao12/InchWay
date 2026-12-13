import { request } from './http'
import type { Crs, OrgView, WorkOrderDetail, WorkOrderPage, WorkOrderStatus, WorkOrderSummary } from './types'

export interface WorkOrderQuery {
  status?: WorkOrderStatus
  overdue?: boolean
  page?: number
  size?: number
}

/** 工单列表：超时的排前面；处置单位账号只拿到本单位的。 */
export function fetchWorkOrders(q: WorkOrderQuery): Promise<WorkOrderPage> {
  return request<WorkOrderPage>({ url: '/admin/work-orders', params: { size: 50, ...q } })
}

export function fetchWorkOrder(id: number, crs: Crs): Promise<WorkOrderDetail> {
  return request<WorkOrderDetail>({ url: `/admin/work-orders/${id}`, params: { crs } })
}

export function dispatchWorkOrder(id: number, orgId: number, comment?: string): Promise<WorkOrderSummary> {
  return request<WorkOrderSummary>({ method: 'POST', url: `/admin/work-orders/${id}/dispatch`, data: { orgId, comment } })
}

export function returnWorkOrder(id: number, comment: string): Promise<WorkOrderSummary> {
  return request<WorkOrderSummary>({ method: 'POST', url: `/admin/work-orders/${id}/return`, data: { comment } })
}

export function acceptWorkOrder(id: number): Promise<WorkOrderSummary> {
  return request<WorkOrderSummary>({ method: 'POST', url: `/admin/work-orders/${id}/accept` })
}

export function startWorkOrder(id: number): Promise<WorkOrderSummary> {
  return request<WorkOrderSummary>({ method: 'POST', url: `/admin/work-orders/${id}/start` })
}

/** 上传整改照片（multipart：photo + comment）。 */
export function rectifyWorkOrder(id: number, photo: File, comment?: string): Promise<WorkOrderSummary> {
  const form = new FormData()
  form.append('photo', photo)
  if (comment) form.append('comment', comment)
  return request<WorkOrderSummary>({ method: 'POST', url: `/admin/work-orders/${id}/rectification`, data: form })
}

export function verifyWorkOrder(id: number, passed: boolean, comment?: string): Promise<WorkOrderSummary> {
  return request<WorkOrderSummary>({ method: 'POST', url: `/admin/work-orders/${id}/verify`, data: { passed, comment } })
}

/** 组织列表（派单时选处置单位）。 */
export function fetchOrgs(): Promise<OrgView[]> {
  return request<OrgView[]>({ url: '/admin/orgs' })
}
