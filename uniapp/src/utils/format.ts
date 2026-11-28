const pad = (n: number): string => String(n).padStart(2, '0')

/**
 * 时间按北京时间显示（服务对象在国内；后端返回带时区偏移的 ISO 时间）。
 * 不用 Intl：部分小程序基础库对 Intl 的时区支持不全，这里直接按 UTC+8 换算（中国不实行夏令时）。
 */
export function formatTime(iso: string | null | undefined): string {
  if (!iso) {
    return '—'
  }
  const t = Date.parse(iso)
  if (Number.isNaN(t)) {
    return '—'
  }
  const d = new Date(t + 8 * 3600 * 1000)
  return `${pad(d.getUTCMonth() + 1)}-${pad(d.getUTCDate())} ${pad(d.getUTCHours())}:${pad(d.getUTCMinutes())}`
}

export function formatPercent(p: number | null | undefined): string {
  return p == null ? '—' : `${Math.round(p * 100)}%`
}

/** 本地日期（用户在日期选择器里选的那一天）→ YYYY-MM-DD。 */
export function toDateString(timestamp: number): string {
  const d = new Date(timestamp)
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
}

/** 幂等键：同一张照片重试上传时复用（小程序里没有 crypto.randomUUID）。 */
export function newIdempotencyKey(): string {
  const rand = (): string => Math.random().toString(36).slice(2, 10)
  return `${Date.now().toString(36)}-${rand()}-${rand()}`
}

export function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms))
}
