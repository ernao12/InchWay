import { request } from './http'
import type {
  Crs,
  DecisionRequest,
  DecisionResult,
  ObstacleType,
  OriginalPhotoView,
  ReviewQueuePage,
  ReviewTaskDetail,
} from './types'

/** 待复核队列，按优先级由高到低（审核员、运营、超级管理员）。 */
export function fetchReviewQueue(page = 1, size = 100): Promise<ReviewQueuePage> {
  return request<ReviewQueuePage>({ url: '/admin/review-tasks', params: { page, size } })
}

export function fetchReviewTask(id: number, crs: Crs): Promise<ReviewTaskDetail> {
  return request<ReviewTaskDetail>({ url: `/admin/review-tasks/${id}`, params: { crs } })
}

export function decideReviewTask(id: number, body: DecisionRequest): Promise<DecisionResult> {
  return request<DecisionResult>({ method: 'POST', url: `/admin/review-tasks/${id}/decision`, data: body })
}

/** 原图的临时链接；每次调用后端都记一条审计。 */
export function fetchOriginalPhoto(id: number): Promise<OriginalPhotoView> {
  return request<OriginalPhotoView>({ url: `/admin/review-tasks/${id}/original-photo` })
}

/** 分类体系（不需要登录）。 */
export function fetchObstacleTypes(): Promise<ObstacleType[]> {
  return request<ObstacleType[]>({ url: '/obstacle-types' })
}
