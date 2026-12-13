const timeFormat = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hourCycle: 'h23',
})

/** 时间一律按北京时间显示（服务对象在国内；后端返回带时区偏移的 ISO 时间）。 */
export function formatTime(iso: string | null | undefined): string {
  if (!iso) {
    return '—'
  }
  const d = new Date(iso)
  return Number.isNaN(d.getTime()) ? '—' : timeFormat.format(d)
}

const clockFormat = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hourCycle: 'h23',
})

/** 时分秒（北京时间），用于“更新于”。 */
export function formatClock(d: Date): string {
  return clockFormat.format(d)
}

export function formatPercent(p: number): string {
  return `${Math.round(p * 100)}%`
}

/** 时长：不到 1 小时按分钟，不到 2 天按小时（一位小数），再长按天。 */
export function formatHours(hours: number): string {
  if (hours < 1) {
    return `${Math.max(1, Math.round(hours * 60))} 分钟`
  }
  if (hours < 48) {
    return `${(Math.round(hours * 10) / 10).toString()} 小时`
  }
  return `${(Math.round((hours / 24) * 10) / 10).toString()} 天`
}

const HTML_ESCAPES: Record<string, string> = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }

export function escapeHtml(s: string): string {
  return s.replace(/[&<>"']/g, (ch) => HTML_ESCAPES[ch] ?? ch)
}

const dateTimeFormat = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hourCycle: 'h23',
})

/** 月日时分秒（北京时间），用于证据表这类同一分钟里可能有多条记录的地方。 */
export function formatDateTime(iso: string | null | undefined): string {
  if (!iso) {
    return '—'
  }
  const d = new Date(iso)
  return Number.isNaN(d.getTime()) ? '—' : dateTimeFormat.format(d)
}
