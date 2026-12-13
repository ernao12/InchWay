<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import type { EventTimeline, TimelineEvidence } from '../api/types'
import { formatDateTime, formatPercent } from '../utils/format'
import { EVIDENCE_LABEL, STATUS_LABEL } from '../utils/labels'

/*
 * 事件可信度时间线（规划 §7.3 ★ 答辩主图）：
 * - 横轴时间（北京时间），纵轴 P(t)（0–1）；曲线 2 px，单一系列，图名即说明，不另设图例框；
 * - 三条阈值参考线用虚线，并在右侧直接标注文字；网格线用实线细灰，退在后面；
 * - 证据标记 ≥ 8 px、外加 2 px 底色描边，按形状区分：▲ 上报、● 确认、▼ 否认、◆ 复核或验收，配图例；
 * - 悬停：十字线吸附到最近的采样点；标记的命中区 24 px，悬停或键盘聚焦显示 Δℓ、信誉、AI 概率；
 * - 同一数据的表格视图（证据表）由父组件放在图下方，提示框里的信息在表里都能找到。
 */
const props = defineProps<{ timeline: EventTimeline }>()

const SERIES = '#2a78d6'
const SURFACE = '#ffffff'
const HEIGHT = 300
const MARGIN = { top: 18, right: 150, bottom: 34, left: 48 }
const MARKER_R = 5
const TIME_STEPS = [
  60_000, 5 * 60_000, 10 * 60_000, 30 * 60_000, 3_600_000, 2 * 3_600_000, 6 * 3_600_000, 12 * 3_600_000,
  86_400_000, 2 * 86_400_000, 7 * 86_400_000,
]
/** 刻度按北京时间对齐（UTC+8，不实行夏令时）。 */
const BEIJING_OFFSET = 8 * 3_600_000

const box = ref<HTMLDivElement | null>(null)
const width = ref(760)
let observer: ResizeObserver | null = null

onMounted(() => {
  if (!box.value) return
  width.value = Math.max(420, box.value.clientWidth)
  observer = new ResizeObserver((entries) => {
    const w = entries[0]?.contentRect.width
    if (w) width.value = Math.max(420, w)
  })
  observer.observe(box.value)
})

onBeforeUnmount(() => observer?.disconnect())

const plotW = computed(() => width.value - MARGIN.left - MARGIN.right)
const plotH = HEIGHT - MARGIN.top - MARGIN.bottom

const curveTimes = computed(() => props.timeline.curve.map((p) => Date.parse(p.t)))

const domain = computed<[number, number]>(() => {
  const ts = curveTimes.value
  if (ts.length === 0) {
    const now = Date.parse(props.timeline.now)
    return [now - 60_000, now]
  }
  let lo = ts[0] ?? 0
  let hi = ts[ts.length - 1] ?? 0
  if (hi - lo < 60_000) {
    lo -= 30_000
    hi += 30_000
  }
  return [lo, hi]
})

function x(t: number): number {
  const [lo, hi] = domain.value
  return MARGIN.left + ((t - lo) / (hi - lo)) * plotW.value
}

function y(p: number): number {
  return MARGIN.top + (1 - p) * plotH
}

const linePath = computed(() =>
  props.timeline.curve
    .map((pt, i) => `${i === 0 ? 'M' : 'L'}${x(Date.parse(pt.t)).toFixed(1)},${y(pt.p).toFixed(1)}`)
    .join(' '),
)

const thresholds = computed(() => {
  const t = props.timeline.thresholds
  return [
    { key: 'on', value: t.on, text: `${t.on.toFixed(2)} 升为生效` },
    { key: 'keep', value: t.keep, text: `${t.keep.toFixed(2)} 跌破转待确认` },
    { key: 'off', value: t.off, text: `${t.off.toFixed(2)} 跌破即失效` },
  ]
})

const yTicks = [0, 0.5, 1]

const tickFormatters = {
  time: new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }),
  dateTime: new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'Asia/Shanghai',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    hourCycle: 'h23',
  }),
  date: new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', month: '2-digit', day: '2-digit' }),
}

const xTicks = computed(() => {
  const [lo, hi] = domain.value
  const maxTicks = Math.max(2, Math.floor(plotW.value / 110))
  const step = TIME_STEPS.find((s) => (hi - lo) / s <= maxTicks) ?? TIME_STEPS[TIME_STEPS.length - 1] ?? 86_400_000
  const format =
    step >= 86_400_000 ? tickFormatters.date : hi - lo > 86_400_000 ? tickFormatters.dateTime : tickFormatters.time
  const ticks: { t: number; label: string }[] = []
  for (let t = Math.ceil((lo + BEIJING_OFFSET) / step) * step - BEIJING_OFFSET; t <= hi; t += step) {
    ticks.push({ t, label: format.format(new Date(t)) })
  }
  return ticks
})

type Shape = 'up' | 'circle' | 'down' | 'diamond'

function shapeOf(kind: string): Shape {
  if (kind === 'REPORT') return 'up'
  if (kind === 'CONFIRM') return 'circle'
  if (kind === 'DENY') return 'down'
  return 'diamond'
}

function shapePath(shape: Shape, cx: number, cy: number, r: number): string {
  switch (shape) {
    case 'up':
      return `M${cx},${cy - r * 1.25} L${cx + r * 1.15},${cy + r * 0.85} L${cx - r * 1.15},${cy + r * 0.85} Z`
    case 'down':
      return `M${cx},${cy + r * 1.25} L${cx + r * 1.15},${cy - r * 0.85} L${cx - r * 1.15},${cy - r * 0.85} Z`
    case 'diamond':
      return `M${cx},${cy - r * 1.3} L${cx + r * 1.3},${cy} L${cx},${cy + r * 1.3} L${cx - r * 1.3},${cy} Z`
    default:
      return `M${cx - r},${cy} a${r},${r} 0 1,0 ${2 * r},0 a${r},${r} 0 1,0 ${-2 * r},0`
  }
}

const legend: { shape: Shape; text: string }[] = [
  { shape: 'up', text: '上报' },
  { shape: 'circle', text: '确认还在' },
  { shape: 'down', text: '否认' },
  { shape: 'diamond', text: '复核或验收' },
]

interface Marker {
  ev: TimelineEvidence
  cx: number
  cy: number
  shape: Shape
}

const markers = computed<Marker[]>(() =>
  props.timeline.evidence.map((ev) => ({
    ev,
    cx: x(Date.parse(ev.createdAt)),
    cy: y(ev.credibilityAfter),
    shape: shapeOf(ev.kind),
  })),
)

const endPoint = computed(() => {
  const last = props.timeline.curve[props.timeline.curve.length - 1]
  return last ? { cx: x(Date.parse(last.t)), cy: y(last.p), p: last.p } : null
})
const live = computed(() => ['PENDING', 'ACTIVE'].includes(props.timeline.event.status))

type Hover = { kind: 'curve'; index: number } | { kind: 'evidence'; marker: Marker } | null
const hover = ref<Hover>(null)

function onPlotMove(e: PointerEvent): void {
  const svg = e.currentTarget as SVGSVGElement
  const rect = svg.getBoundingClientRect()
  const px = ((e.clientX - rect.left) / rect.width) * width.value
  const [lo, hi] = domain.value
  const t = lo + ((px - MARGIN.left) / plotW.value) * (hi - lo)
  const ts = curveTimes.value
  if (ts.length === 0) return
  let best = 0
  for (let i = 1; i < ts.length; i++) {
    if (Math.abs((ts[i] ?? 0) - t) < Math.abs((ts[best] ?? 0) - t)) best = i
  }
  if (hover.value?.kind !== 'evidence') {
    hover.value = { kind: 'curve', index: best }
  }
}

function onPlotLeave(): void {
  if (hover.value?.kind === 'curve') hover.value = null
}

const hoverPoint = computed(() => {
  const h = hover.value
  if (!h) return null
  if (h.kind === 'evidence') return { cx: h.marker.cx, cy: h.marker.cy }
  const pt = props.timeline.curve[h.index]
  return pt ? { cx: x(Date.parse(pt.t)), cy: y(pt.p), pt } : null
})

/** 提示框放在点的右侧，靠近右边缘时翻到左侧（单位：占图宽的百分比，随容器缩放）。 */
const tooltipStyle = computed(() => {
  const p = hoverPoint.value
  if (!p) return {}
  const flip = p.cx > width.value * 0.6
  return {
    left: `${(p.cx / width.value) * 100}%`,
    top: `${(p.cy / HEIGHT) * 100}%`,
    transform: flip ? 'translate(calc(-100% - 14px), -50%)' : 'translate(14px, -50%)',
  }
})

function signed(v: number): string {
  return `${v >= 0 ? '+' : '−'}${Math.abs(v).toFixed(2)}`
}

function evidenceAria(ev: TimelineEvidence): string {
  const who = ev.userName ? `，${ev.userName}` : ''
  return `${EVIDENCE_LABEL[ev.kind] ?? ev.kind}${who}，${formatDateTime(ev.createdAt)}，可信度 ${formatPercent(
    ev.credibilityBefore,
  )} 到 ${formatPercent(ev.credibilityAfter)}`
}

const summary = computed(() => {
  const ev = props.timeline.evidence
  return `可信度时间线：共 ${ev.length} 条证据，${live.value ? '当前' : '最终'}可信度 ${formatPercent(
    props.timeline.event.credibility,
  )}。每条证据的数值见下方证据表。`
})
</script>

<template>
  <div class="timeline">
    <ul class="legend" aria-label="证据图例">
      <li v-for="item in legend" :key="item.shape">
        <svg width="14" height="14" viewBox="0 0 14 14" aria-hidden="true">
          <path :d="shapePath(item.shape, 7, 7, 4)" :fill="SERIES" />
        </svg>
        {{ item.text }}
      </li>
    </ul>
    <div ref="box" class="chart-box">
      <svg
        :viewBox="`0 0 ${width} ${HEIGHT}`"
        :width="width"
        :height="HEIGHT"
        role="group"
        :aria-label="summary"
        @pointermove="onPlotMove"
        @pointerleave="onPlotLeave"
      >
        <!-- 网格线与纵轴刻度：实线细灰，退在后面 -->
        <g class="grid" aria-hidden="true">
          <line
            v-for="p in yTicks"
            :key="`g${p}`"
            :x1="MARGIN.left"
            :x2="MARGIN.left + plotW"
            :y1="y(p)"
            :y2="y(p)"
          />
          <text v-for="p in yTicks" :key="`t${p}`" :x="MARGIN.left - 8" :y="y(p) + 4" text-anchor="end">
            {{ Math.round(p * 100) }}%
          </text>
          <text
            v-for="tick in xTicks"
            :key="`x${tick.t}`"
            :x="x(tick.t)"
            :y="HEIGHT - 10"
            text-anchor="middle"
          >
            {{ tick.label }}
          </text>
        </g>

        <!-- 阈值参考线：虚线，右侧直接标注 -->
        <g class="thresholds" aria-hidden="true">
          <template v-for="th in thresholds" :key="th.key">
            <line :x1="MARGIN.left" :x2="MARGIN.left + plotW" :y1="y(th.value)" :y2="y(th.value)" />
            <text :x="MARGIN.left + plotW + 8" :y="y(th.value) + 4">{{ th.text }}</text>
          </template>
        </g>

        <!-- 十字线 -->
        <line
          v-if="hoverPoint"
          class="crosshair"
          :x1="hoverPoint.cx"
          :x2="hoverPoint.cx"
          :y1="MARGIN.top"
          :y2="MARGIN.top + plotH"
          aria-hidden="true"
        />

        <path :d="linePath" class="curve" :stroke="SERIES" aria-hidden="true" />

        <!-- 末端标注：活事件是“当前”，已结束的是“最终” -->
        <g v-if="endPoint" aria-hidden="true">
          <circle :cx="endPoint.cx" :cy="endPoint.cy" r="4" :fill="SERIES" :stroke="SURFACE" stroke-width="2" />
          <text class="end-label" :x="endPoint.cx - 8" :y="endPoint.cy - 10" text-anchor="end">
            {{ live ? '当前' : '最终' }} {{ formatPercent(endPoint.p) }}
          </text>
        </g>

        <!-- 证据标记：命中区 24 px，可用 Tab 聚焦 -->
        <g
          v-for="m in markers"
          :key="m.ev.id"
          class="marker"
          tabindex="0"
          role="img"
          :aria-label="evidenceAria(m.ev)"
          @pointerenter="hover = { kind: 'evidence', marker: m }"
          @pointerleave="hover = null"
          @focus="hover = { kind: 'evidence', marker: m }"
          @blur="hover = null"
        >
          <circle :cx="m.cx" :cy="m.cy" r="12" fill="transparent" />
          <path :d="shapePath(m.shape, m.cx, m.cy, MARKER_R)" :fill="SERIES" :stroke="SURFACE" stroke-width="2" />
        </g>
      </svg>

      <div v-if="hover && hoverPoint" class="tooltip" :style="tooltipStyle" role="tooltip">
        <template v-if="hover.kind === 'evidence'">
          <p class="tip-value">
            {{ formatPercent(hover.marker.ev.credibilityBefore) }} → {{ formatPercent(hover.marker.ev.credibilityAfter) }}
          </p>
          <p>{{ EVIDENCE_LABEL[hover.marker.ev.kind] ?? hover.marker.ev.kind }} · Δℓ {{ signed(hover.marker.ev.deltaLogOdds) }}</p>
          <p v-if="hover.marker.ev.userName">
            {{ hover.marker.ev.userName }}（信誉 {{ hover.marker.ev.reliability?.toFixed(2) ?? '—' }}）
          </p>
          <p v-if="hover.marker.ev.aiProb != null">AI 概率 {{ formatPercent(hover.marker.ev.aiProb) }}</p>
          <p v-if="hover.marker.ev.weight !== 1">多样性折扣权重 {{ hover.marker.ev.weight.toFixed(2) }}</p>
          <p class="muted">
            {{ formatDateTime(hover.marker.ev.createdAt) }} · 之后{{ STATUS_LABEL[hover.marker.ev.statusAfter] ?? hover.marker.ev.statusAfter }}
          </p>
        </template>
        <template v-else-if="'pt' in hoverPoint && hoverPoint.pt">
          <p class="tip-value">{{ formatPercent(hoverPoint.pt.p) }}</p>
          <p class="muted">{{ formatDateTime(hoverPoint.pt.t) }}</p>
        </template>
      </div>
    </div>
  </div>
</template>

<style scoped>
.legend {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 16px;
  margin: 0 0 6px;
  padding: 0;
  list-style: none;
  font-size: 13px;
  color: var(--iw-muted);
}

.legend li {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.chart-box {
  position: relative;
  width: 100%;
}

/* 只作用于图本身，图例里的小图标保持 14 px */
.chart-box > svg {
  display: block;
  width: 100%;
  height: auto;
  overflow: visible;
}

.legend svg {
  flex-shrink: 0;
}

.grid line {
  stroke: #e4e7ed;
  stroke-width: 1;
}

.grid text,
.thresholds text {
  fill: var(--iw-muted);
  font-size: 12px;
}

.thresholds line {
  stroke: #8f959e;
  stroke-width: 1;
  stroke-dasharray: 5 4;
}

.crosshair {
  stroke: #8f959e;
  stroke-width: 1;
}

.curve {
  fill: none;
  stroke-width: 2;
  stroke-linejoin: round;
  stroke-linecap: round;
}

.end-label {
  fill: var(--iw-text);
  font-size: 12px;
  font-weight: 600;
}

.marker {
  cursor: pointer;
  outline: none;
}

.marker:focus-visible path {
  stroke: var(--iw-text);
}

.tooltip {
  position: absolute;
  z-index: 10;
  min-width: 140px;
  padding: 8px 10px;
  background: #fff;
  border: 1px solid var(--iw-border);
  border-radius: 6px;
  box-shadow: 0 4px 12px rgba(0, 0, 0, 0.08);
  font-size: 13px;
  pointer-events: none;
  white-space: nowrap;
}

.tooltip p {
  margin: 2px 0;
}

.tip-value {
  font-size: 15px;
  font-weight: 600;
  color: var(--iw-text);
}

.muted {
  color: var(--iw-muted);
}
</style>
