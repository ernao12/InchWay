import L from 'leaflet'
import type { MapEvent } from '../api/types'

/**
 * 事件点样式（规划 §7.3）：
 * - 颜色按严重度：3/4/5 级为警告、严重、危急的状态色，1–2 级用中性灰；
 * - 形状按大类（地图散点不按类别上色）：A 圆、B 方、C 三角、D 菱形、E 六边形；
 * - 待确认为半透明加虚线描边，生效为实心；复发 ≥ 2 次在右上角标次数。
 * 颜色总配形状和文字（弹窗、右侧列表），不单独表达含义。
 */
export function severityColor(severity: number): string {
  if (severity >= 5) return '#d03b3b'
  if (severity === 4) return '#ec835a'
  if (severity === 3) return '#fab219'
  return '#8f959e'
}

const SIZE = 24
const OUTLINE = '#1f2329'

function shape(category: string, attrs: string): string {
  const c = SIZE / 2
  const r = SIZE / 2 - 3
  switch (category) {
    case 'A':
      return `<circle cx="${c}" cy="${c}" r="${r}" ${attrs}/>`
    case 'B':
      return `<rect x="4" y="4" width="${SIZE - 8}" height="${SIZE - 8}" rx="2" ${attrs}/>`
    case 'C':
      return `<polygon points="${c},3 ${SIZE - 3},${SIZE - 4} 3,${SIZE - 4}" ${attrs}/>`
    case 'D':
      return `<polygon points="${c},2 ${SIZE - 2},${c} ${c},${SIZE - 2} 2,${c}" ${attrs}/>`
    default: {
      // E 及未知大类：六边形
      const points = Array.from({ length: 6 }, (_, i) => {
        const a = (Math.PI / 3) * i - Math.PI / 2
        return `${(c + r * Math.cos(a)).toFixed(1)},${(c + r * Math.sin(a)).toFixed(1)}`
      }).join(' ')
      return `<polygon points="${points}" ${attrs}/>`
    }
  }
}

export interface MarkerStyle {
  category: string
  severity: number
  pending: boolean
  recurrenceCount?: number
  selected?: boolean
}

/** 生成事件点的 SVG（地图图标、图例、列表共用）。只拼接常量和数字，不含接口返回的文字。 */
export function markerSvg(style: MarkerStyle): string {
  const attrs = [
    `fill="${severityColor(style.severity)}"`,
    `fill-opacity="${style.pending ? 0.45 : 1}"`,
    `stroke="${OUTLINE}"`,
    `stroke-width="${style.selected ? 3 : 1.5}"`,
    style.pending ? 'stroke-dasharray="3 2"' : '',
  ].join(' ')
  const n = Math.trunc(style.recurrenceCount ?? 0)
  const badge =
    n >= 2
      ? `<circle cx="${SIZE - 5}" cy="5" r="5" fill="${OUTLINE}"/>` +
        `<text x="${SIZE - 5}" y="8" font-size="8" font-family="sans-serif" text-anchor="middle" fill="#fff">${Math.min(n, 9)}</text>`
      : ''
  return (
    `<svg xmlns="http://www.w3.org/2000/svg" width="${SIZE}" height="${SIZE}" viewBox="0 0 ${SIZE} ${SIZE}" aria-hidden="true">` +
    `${shape(style.category, attrs)}${badge}</svg>`
  )
}

export function eventIcon(ev: MapEvent, selected: boolean): L.DivIcon {
  return L.divIcon({
    className: 'iw-marker',
    html: markerSvg({
      category: ev.category,
      severity: ev.severity,
      pending: ev.status === 'PENDING',
      recurrenceCount: ev.recurrenceCount,
      selected,
    }),
    iconSize: [SIZE, SIZE],
    iconAnchor: [SIZE / 2, SIZE / 2],
    popupAnchor: [0, -SIZE / 2],
  })
}
