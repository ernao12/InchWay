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
