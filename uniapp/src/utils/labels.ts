/** 上报状态（后端 ReportView.status）。 */
export const REPORT_STATUS: Record<string, { text: string; tag: 'primary' | 'success' | 'warning' | 'danger' | 'default' }> = {
  AI_PENDING: { text: '识别中', tag: 'default' },
  AI_DONE: { text: '待提交', tag: 'primary' },
  AI_FAILED: { text: '待提交（AI 未识别）', tag: 'warning' },
  IN_REVIEW: { text: '待人工审核', tag: 'warning' },
  SUBMITTED: { text: '已提交 · 新事件', tag: 'success' },
  MERGED: { text: '已提交 · 已合并', tag: 'success' },
  REJECTED: { text: '未通过审核', tag: 'danger' },
}

/** 事件状态（fusion-core EventStatus）。 */
export const EVENT_STATUS: Record<string, string> = {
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

/** 严重度 3/4/5 级的名称（规划 §7.3）；1–2 级只显示级数。 */
const SEVERITY_NAME: Record<number, string> = { 3: '警告', 4: '严重', 5: '危急' }

export function severityText(severity: number): string {
  const name = SEVERITY_NAME[severity]
  return name ? `${severity} 级 ${name}` : `${severity} 级`
}

/** 严重度色阶的档位：5 级红、4 级橙、3 级黄、1–2 级灰。小程序地图的标记图标按档位取（static/route/active-red.png 等）。 */
export type SeverityLevel = 'red' | 'orange' | 'yellow' | 'gray'

const SEVERITY_COLORS: Record<SeverityLevel, string> = { red: '#d03b3b', orange: '#ec835a', yellow: '#fab219', gray: '#8f959e' }

export function severityLevel(severity: number): SeverityLevel {
  if (severity >= 5) return 'red'
  if (severity === 4) return 'orange'
  if (severity === 3) return 'yellow'
  return 'gray'
}

/** 严重度色阶，与管理端地图一致（web-admin/src/map/markers.ts）；颜色之外总有文字说明严重度。 */
export function severityColor(severity: number): string {
  return SEVERITY_COLORS[severityLevel(severity)]
}

/** 距离：1 公里以上按公里，保留一位小数。 */
export function distanceText(meters: number): string {
  return meters >= 1000 ? `${(meters / 1000).toFixed(1)} 公里` : `${Math.round(meters)} 米`
}

/** 求助类型（后端 NeedType），志愿者申请时选擅长的类型。 */
export const NEED_TYPES: { value: 'GUIDE_CROSSING' | 'FIND_ENTRANCE' | 'CARRY' | 'OTHER'; label: string }[] = [
  { value: 'GUIDE_CROSSING', label: '引导过街' },
  { value: 'FIND_ENTRANCE', label: '找出入口' },
  { value: 'CARRY', label: '搬抬' },
  { value: 'OTHER', label: '其他' },
]

/** 出行画像（后端 Profile），顺序即路线页里的排列顺序。 */
export const PROFILES: { value: 'WC_M' | 'WC_E' | 'STR' | 'LUG' | 'VI' | 'ELD'; label: string }[] = [
  { value: 'WC_M', label: '手动轮椅' },
  { value: 'WC_E', label: '电动轮椅' },
  { value: 'STR', label: '婴儿车' },
  { value: 'LUG', label: '拉杆箱' },
  { value: 'VI', label: '视障' },
  { value: 'ELD', label: '老年' },
]

/** 路网边类型（后端 ped_edge.edge_type）。 */
export const EDGE_TYPE_LABEL: Record<string, string> = {
  SIDEWALK: '人行道',
  CROSSING: '过街',
  CURB_RAMP: '缘石坡道',
  RAMP: '坡道',
  STAIRS: '台阶',
  ELEVATOR: '电梯',
  ESCALATOR: '扶梯',
  FOOTWAY: '步行道',
}
