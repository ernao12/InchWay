import { request, upload } from './http'
import type {
  Crs,
  LoginResult,
  MyReportSummary,
  ObstacleType,
  ReportTimeline,
  ReportPage,
  ReportView,
  SubmitRequest,
  UserView,
  SubmitResult,
} from './types'

export function login(username: string, password: string): Promise<LoginResult> {
  return request<LoginResult>({ url: '/auth/login', method: 'POST', data: { username, password } })
}

/** 当前登录用户（角色可能已被后台改过，比如志愿者申请通过）。 */
export function fetchMe(): Promise<UserView> {
  return request<UserView>({ url: '/auth/me' })
}

export function logout(): Promise<null> {
  return request<null>({ url: '/auth/logout', method: 'POST' })
}

/** 分类体系（不需要登录）。 */
export function listObstacleTypes(): Promise<ObstacleType[]> {
  return request<ObstacleType[]>({ url: '/obstacle-types' })
}

export interface DraftInput {
  filePath: string
  lng: number
  lat: number
  crs: Crs
  /** 定位精度（米） */
  accuracy?: number
  /** 同一张照片重试时用同一个 Key，后端返回同一条草稿 */
  idempotencyKey: string
}

/** 上传照片和位置建草稿；AI 识别在后台进行，之后轮询 getReport。 */
export function createDraft(input: DraftInput): Promise<ReportView> {
  const formData: Record<string, string> = {
    lng: String(input.lng),
    lat: String(input.lat),
    crs: input.crs,
  }
  if (input.accuracy != null && Number.isFinite(input.accuracy)) {
    formData.accuracy = String(Math.round(input.accuracy * 10) / 10)
  }
  return upload<ReportView>({
    url: '/reports/drafts',
    filePath: input.filePath,
    name: 'photo',
    formData,
    header: { 'Idempotency-Key': input.idempotencyKey },
  })
}

export function getReport(id: number, crs: Crs): Promise<ReportView> {
  return request<ReportView>({ url: `/reports/${id}`, data: { crs } })
}

export function submitReport(id: number, body: SubmitRequest): Promise<SubmitResult> {
  return request<SubmitResult>({ url: `/reports/${id}/submit`, method: 'POST', data: body })
}

export function myReports(page: number, size: number, crs: Crs): Promise<ReportPage> {
  return request<ReportPage>({ url: '/reports/mine', data: { page, size, crs } })
}

/** “我的上报”页顶部：上报条数、合计帮助路线绕开障碍的次数（FR-U04）。 */
export function myReportSummary(): Promise<MyReportSummary> {
  return request<MyReportSummary>({ url: '/reports/mine/summary' })
}

/** 一条上报的状态时间线：AI 初筛 → 提交 → 复核 → 生效或失效 → 派单 → 整改 → 办结（FR-U04）。 */
export function reportTimeline(id: number): Promise<ReportTimeline> {
  return request<ReportTimeline>({ url: `/reports/${id}/timeline` })
}
