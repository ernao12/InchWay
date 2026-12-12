/*
 * 逐段说明（FR-U07；视障用户不看地图，要能“听懂”路线怎么走）：
 * 把路线的分段按顺序合成几句话——同类型、方向没有明显变化的相邻分段合成一步；
 * 每一步先说转向（按上一步结尾和这一步开头的走向算），再说走什么、走多远；
 * 过街说有没有信号灯，坡道说坡度；路线上还剩的障碍挂在离它最近的那一步后面。
 * 分段只有类型、长度、坡度和信号灯，没有路名，所以说“沿人行道走约 120 米”。
 * 路线坐标和障碍坐标在同一个坐标系里（接口按 crs 返回）就行，这里只量距离和方向，不做坐标换算（铁律 1）。
 */
import type { RouteEvent, RouteSegment } from '../api/types'
import { distanceMeters, type Point } from './geo'
import { EDGE_TYPE_LABEL } from './labels'

export interface RouteStep {
  text: string
  edgeType: string
  lengthM: number
}

/** 同类型的相邻分段方向变化超过这个角度就拆成两步（拐弯要单独说）。 */
const SPLIT_TURN_DEG = 45
/** 量一段的走向时，取开头或结尾这么长的一截（太短会被路口的小折点带偏）。 */
const HEADING_SPAN_M = 12
/** 电梯、扶梯不合并，每部单独说。 */
const NO_MERGE = new Set(['ELEVATOR', 'ESCALATOR'])
/**
 * 终点是地铁站时，路线最后一段是试点路网里人工建的进站边（编号为负，从出入口连到站厅中心点）：
 * 长度是两点的直线距离、走向也是假的，所以不说转向和距离，只说从哪个口怎么进站。
 */
const STATION_LEG_VERB: Record<string, string> = {
  STAIRS: '走楼梯进站',
  ELEVATOR: '坐直梯进站',
  ESCALATOR: '坐扶梯进站',
  RAMP: '走坡道进站',
}

const toRad = (d: number): number => (d * Math.PI) / 180

function bearing(a: Point, b: Point): number {
  const y = Math.sin(toRad(b.lng - a.lng)) * Math.cos(toRad(b.lat))
  const x =
    Math.cos(toRad(a.lat)) * Math.sin(toRad(b.lat)) -
    Math.sin(toRad(a.lat)) * Math.cos(toRad(b.lat)) * Math.cos(toRad(b.lng - a.lng))
  return ((Math.atan2(y, x) * 180) / Math.PI + 360) % 360
}

/** to 相对 from 的转角，(-180, 180]，正数是右转。 */
function turnAngle(from: number, to: number): number {
  let d = (to - from) % 360
  if (d > 180) d -= 360
  if (d <= -180) d += 360
  return d
}

class Polyline {
  readonly pts: Point[]
  readonly cum: number[]

  constructor(path: number[][]) {
    this.pts = path.map((p) => ({ lng: p[0], lat: p[1] }))
    this.cum = [0]
    for (let i = 1; i < this.pts.length; i++) this.cum.push(this.cum[i - 1] + distanceMeters(this.pts[i - 1], this.pts[i]))
  }

  get length(): number {
    return this.cum[this.cum.length - 1] ?? 0
  }

  /** 沿线走到 d 米处的点。 */
  at(d: number): Point {
    const n = this.pts.length
    if (d <= 0 || n < 2) return this.pts[0]
    if (d >= this.length) return this.pts[n - 1]
    let i = 1
    while (i < n - 1 && this.cum[i] < d) i++
    const span = this.cum[i] - this.cum[i - 1]
    const k = span > 0 ? (d - this.cum[i - 1]) / span : 0
    const a = this.pts[i - 1]
    const b = this.pts[i]
    return { lng: a.lng + (b.lng - a.lng) * k, lat: a.lat + (b.lat - a.lat) * k }
  }

  /** 从 d0 到 d1 这一截的走向；太短（不到 1 米）时返回 NaN。 */
  heading(d0: number, d1: number): number {
    if (d1 - d0 < 1) return Number.NaN
    return bearing(this.at(d0), this.at(d1))
  }

  /** p 投影到折线上的位置（沿线距离）。每一小段内用以起点为原点的平面近似，几十米的范围内足够准。 */
  locate(p: Point): number {
    let bestAlong = 0
    let bestD = Number.POSITIVE_INFINITY
    for (let i = 1; i < this.pts.length; i++) {
      const a = this.pts[i - 1]
      const b = this.pts[i]
      const kx = 111_320 * Math.cos(toRad(a.lat))
      const ky = 110_574
      const bx = (b.lng - a.lng) * kx
      const by = (b.lat - a.lat) * ky
      const px = (p.lng - a.lng) * kx
      const py = (p.lat - a.lat) * ky
      const len2 = bx * bx + by * by
      const t = len2 > 0 ? Math.max(0, Math.min(1, (px * bx + py * by) / len2)) : 0
      const d = Math.hypot(px - t * bx, py - t * by)
      if (d < bestD) {
        bestD = d
        bestAlong = this.cum[i - 1] + t * (this.cum[i] - this.cum[i - 1])
      }
    }
    return bestAlong
  }
}

interface Draft {
  edgeType: string
  start: number
  end: number
  lengthM: number
  allSignal: boolean
  maxSlope: number
  startHeading: number
  endHeading: number
  notes: string[]
  /** 进站边（见 STATION_LEG_VERB）。 */
  stationLeg: boolean
}

function lengthText(m: number): string {
  if (m < 20) return `${Math.max(1, Math.round(m))} 米`
  if (m < 1000) return `约 ${Math.round(m / 5) * 5} 米`
  return `约 ${(m / 1000).toFixed(1)} 公里`
}

function turnText(angle: number): string {
  if (Number.isNaN(angle)) return '接着'
  const a = Math.abs(angle)
  if (a < 30) return '继续直行'
  if (a > 150) return '掉头'
  const side = angle > 0 ? '右' : '左'
  return a < 60 ? `向${side}前方走` : `${side}转`
}

function actionText(s: Draft): string {
  const label = EDGE_TYPE_LABEL[s.edgeType] ?? '步行道'
  switch (s.edgeType) {
    case 'CROSSING':
      return `过街 ${lengthText(s.lengthM)}，${s.allSignal ? '有信号灯' : '没有信号灯，注意来车'}`
    case 'STAIRS':
      return `走台阶 ${lengthText(s.lengthM)}`
    case 'RAMP':
    case 'CURB_RAMP':
      return `走${label} ${lengthText(s.lengthM)}${s.maxSlope >= 1 ? `，坡度 ${s.maxSlope.toFixed(1)}%` : ''}`
    case 'ELEVATOR':
      return '乘电梯'
    case 'ESCALATOR':
      return '乘扶梯'
    default:
      return `沿${label}走 ${lengthText(s.lengthM)}`
  }
}

/**
 * @param path 路线坐标 [[lng, lat], …]
 * @param segments 路线分段（按顺序）
 * @param events 路线上还剩的障碍
 * @param destination 终点名称，如“终点”“花庄站”
 * @param entrance 终点是地铁站时推荐的出入口编号（如“C”），用来说最后的进站方式
 */
export function buildSteps(path: number[][], segments: RouteSegment[], events: RouteEvent[], destination: string,
  entrance: string | null = null): RouteStep[] {
  if (path.length < 2 || segments.length === 0) return []
  const line = new Polyline(path)
  const total = segments.reduce((sum, s) => sum + s.lengthM, 0)
  const scale = total > 0 ? line.length / total : 1
  const drafts: Draft[] = []
  let pos = 0
  for (const [i, seg] of segments.entries()) {
    const stationLeg = entrance !== null && i === segments.length - 1 && seg.edgeId < 0
      && seg.edgeType in STATION_LEG_VERB
    const start = pos
    const end = pos + seg.lengthM * scale
    pos = end
    const startHeading = line.heading(start, Math.min(end, start + HEADING_SPAN_M))
    const endHeading = line.heading(Math.max(start, end - HEADING_SPAN_M), end)
    const slope = Math.abs(seg.slopePct ?? 0)
    const last = drafts[drafts.length - 1]
    const bend = last ? Math.abs(turnAngle(last.endHeading, startHeading)) : 0
    const sameWay = Number.isNaN(bend) || bend <= SPLIT_TURN_DEG
    if (last && !stationLeg && !last.stationLeg && last.edgeType === seg.edgeType && !NO_MERGE.has(seg.edgeType)
      && sameWay) {
      last.end = end
      last.lengthM += seg.lengthM
      last.allSignal = last.allSignal && seg.signal === true
      last.maxSlope = Math.max(last.maxSlope, slope)
      if (!Number.isNaN(endHeading)) last.endHeading = endHeading
      continue
    }
    drafts.push({
      edgeType: seg.edgeType,
      start,
      end,
      lengthM: seg.lengthM,
      allSignal: seg.signal === true,
      maxSlope: slope,
      startHeading,
      endHeading: Number.isNaN(endHeading) ? startHeading : endHeading,
      notes: [],
      stationLeg,
    })
  }
  for (const e of events) {
    const d = line.locate({ lng: e.lng, lat: e.lat })
    const step = drafts.find((s) => d >= s.start && d <= s.end) ?? drafts[drafts.length - 1]
    step.notes.push(`${e.typeName}${e.status === 'ACTIVE' ? '' : '（待确认）'}`)
  }
  const steps: RouteStep[] = drafts.map((s, i) => {
    const note = s.notes.length ? `；注意：${s.notes.join('、')}` : ''
    if (s.stationLeg) {
      return { text: `到 ${entrance} 口，${STATION_LEG_VERB[s.edgeType]}${note}`, edgeType: s.edgeType, lengthM: 0 }
    }
    const lead = i === 0 ? '从起点出发' : turnText(turnAngle(drafts[i - 1].endHeading, s.startHeading))
    return { text: `${lead}，${actionText(s)}${note}`, edgeType: s.edgeType, lengthM: s.lengthM }
  })
  steps.push({ text: `到达${destination}`, edgeType: 'ARRIVE', lengthM: 0 })
  return steps
}
