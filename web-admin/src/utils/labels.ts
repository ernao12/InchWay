/** 事件状态（fusion-core EventStatus）。 */
export const STATUS_LABEL: Record<string, string> = {
  PENDING: '待确认',
  ACTIVE: '生效',
  EXPIRED: '已失效',
  REJECTED: '已驳回',
  RESOLVED: '已处置',
}

/** 障碍大类（规划 §3.3）。 */
export const CATEGORY_LABEL: Record<string, string> = {
  A: '盲道类',
  B: '坡道与高差类',
  C: '通行空间类',
  D: '设施状态类',
  E: '其他',
}

/** 角色（后端 Role）。 */
export const ROLE_LABEL: Record<string, string> = {
  SUPER_ADMIN: '超级管理员',
  OPERATOR: '运营',
  REVIEWER: '审核员',
  ORG_HANDLER: '处置单位',
  VOLUNTEER: '志愿者',
  PUBLIC: '公众',
  ASSISTED: '求助用户',
}

/** 志愿者资格状态。 */
export const VOLUNTEER_STATUS_LABEL: Record<string, string> = {
  PENDING: '待审核',
  APPROVED: '已通过',
  REJECTED: '已驳回',
  SUSPENDED: '已停用',
}

export const VOLUNTEER_STATUS_COLOR: Record<string, string> = {
  PENDING: '#eda100',
  APPROVED: '#1baf7a',
  REJECTED: '#898781',
  SUSPENDED: '#d03b3b',
}

/** 严重度 3/4/5 级的名称（规划 §7.3）；1–2 级只显示级数。 */
const SEVERITY_NAME: Record<number, string> = { 3: '警告', 4: '严重', 5: '危急' }

export function severityText(severity: number): string {
  const name = SEVERITY_NAME[severity]
  return name ? `${severity} 级 ${name}` : `${severity} 级`
}

/** 进入复核队列的原因（后端 ReviewReason，规划 §4.8(a)）。 */
export const REVIEW_REASON_LABEL: Record<string, string> = {
  AI_FAILED: 'AI 识别失败',
  HIGH_SEVERITY: '严重度高',
  UNCERTAIN: '可信度拿不准',
  LOW_REPUTATION: '上报者信誉低',
  TYPE_CHANGED: '用户改了类型',
}

/** 复核任务的对象：还没融合的上报，或已融合的事件。 */
export const REVIEW_TARGET_LABEL: Record<string, string> = {
  REPORT: '待融合的上报',
  EVENT: '已融合的事件',
}

/** 能做人工复核的角色（与后端 ReviewController 一致；处置单位不能复核）。 */
export const REVIEW_ROLES = ['SUPER_ADMIN', 'OPERATOR', 'REVIEWER']

/** 证据类型（fusion-core EvidenceKind）。时间线上按形状区分：▲ 上报、● 确认、▼ 否认、◆ 复核或验收（规划 §7.3）。 */
export const EVIDENCE_LABEL: Record<string, string> = {
  REPORT: '上报',
  CONFIRM: '确认还在',
  DENY: '否认（已没了）',
  REVIEW_APPROVE: '复核通过',
  REVIEW_REJECT: '复核驳回',
  ORDER_RESOLVED: '工单验收',
}

/** 事件状态的点色（规划 §7.3 状态色）：生效用危急红、待确认用警告黄，已结束的用中性灰；总配文字。 */
export const STATUS_COLOR: Record<string, string> = {
  ACTIVE: '#d03b3b',
  PENDING: '#fab219',
  EXPIRED: '#8f959e',
  REJECTED: '#8f959e',
  RESOLVED: '#8f959e',
}

/** 复核原因的点色：识别失败用警告黄、严重度高用严重橙，其余中性灰。 */
export const REVIEW_REASON_COLOR: Record<string, string> = {
  AI_FAILED: '#fab219',
  HIGH_SEVERITY: '#ec835a',
}

/** 工单状态（后端 WorkOrderStatus，规划 §7.1）。 */
export const WORK_ORDER_STATUS_LABEL: Record<string, string> = {
  TO_DISPATCH: '待派单',
  DISPATCHED: '已派单',
  ACCEPTED: '已接单',
  PROCESSING: '处置中',
  TO_VERIFY: '待验收',
  CLOSED: '已办结',
  CANCELLED: '已取消',
}

/** 工单状态的点色：待办的用警告黄，处置中用主色蓝，办结用中性灰。 */
export const WORK_ORDER_STATUS_COLOR: Record<string, string> = {
  TO_DISPATCH: '#fab219',
  DISPATCHED: '#fab219',
  ACCEPTED: '#2a78d6',
  PROCESSING: '#2a78d6',
  TO_VERIFY: '#ec835a',
  CLOSED: '#8f959e',
  CANCELLED: '#8f959e',
}

/** 工单操作（后端 WorkOrderAction）。 */
export const WORK_ORDER_ACTION_LABEL: Record<string, string> = {
  CREATE: '建单',
  DISPATCH: '派单',
  RETURN: '退回',
  ACCEPT: '接单',
  START: '开始处置',
  RECTIFY: '上传整改照片',
  VERIFY_PASS: '验收通过',
  VERIFY_FAIL: '验收不通过',
  CANCEL: '取消',
}

/** 距时限还有多久（负数表示已超时多久），精确到小时或分钟。 */
export function slaText(deadlineMs: number, nowMs: number): string {
  const diff = deadlineMs - nowMs
  const abs = Math.abs(diff)
  const text = abs >= 3_600_000 ? `${Math.round(abs / 3_600_000)} 小时` : `${Math.max(1, Math.round(abs / 60_000))} 分钟`
  return diff >= 0 ? `剩余 ${text}` : `超时 ${text}`
}
