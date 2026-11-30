<script setup lang="ts">
import { LineChart } from 'echarts/charts'
import { AriaComponent, GridComponent, MarkPointComponent, TooltipComponent } from 'echarts/components'
import { init, use, type ECharts } from 'echarts/core'
import { SVGRenderer } from 'echarts/renderers'
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'

/*
 * 单系列折线图（统计看板，规划 §7.3）：一张图一个量，不用双 Y 轴；单系列不画图例，标题说明画的是什么。
 * 按 dataviz 规范：2px 线、末端标数值、十字准线提示、发丝网格、Y 轴从 0 开始；颜色取分类色第 1 位 #2a78d6。
 * 每个值都能在下方的“按天明细”表里读到，提示框只是补充。
 */
use([LineChart, GridComponent, TooltipComponent, MarkPointComponent, AriaComponent, SVGRenderer])

export interface TrendPoint {
  label: string
  value: number | null
}

const props = defineProps<{
  points: TrendPoint[]
  /** count：整数计数；percent：0–1 的比例，按百分比显示 */
  kind: 'count' | 'percent'
  seriesName: string
  /** 给读屏的整体描述 */
  summary: string
}>()

const SERIES = '#2a78d6'
const GRID = '#e1e0d9'
const BASELINE = '#c3c2b7'
const MUTED = '#898781'
const INK = '#0b0b0b'
const INK_2 = '#52514e'

const el = ref<HTMLDivElement | null>(null)
let chart: ECharts | null = null
let observer: ResizeObserver | null = null

function format(v: number | null | undefined): string {
  if (v === null || v === undefined || Number.isNaN(v)) {
    return '—'
  }
  return props.kind === 'percent' ? `${Math.round(v * 100)}%` : String(v)
}

/** ECharts 的提示框参数（只用到这几个字段）。 */
interface AxisParam {
  axisValueLabel: string
  value: number | null
}

function render(): void {
  if (!chart) {
    return
  }
  const values = props.points.map((p) => p.value)
  // 末端标签放在最后一个有值的点上
  let lastIndex = -1
  values.forEach((v, i) => {
    if (v !== null) lastIndex = i
  })
  // 前后都没有值的孤立点画不出线段，单独画一个点
  const isolated = values.map((v, i) => v !== null && (i === 0 || values[i - 1] === null)
    && (i === values.length - 1 || values[i + 1] === null))
  chart.setOption(
    {
      aria: { enabled: true, label: { description: props.summary } },
      animation: false,
      grid: { left: 8, right: 48, top: 16, bottom: 8, containLabel: true },
      tooltip: {
        trigger: 'axis',
        axisPointer: { type: 'line', lineStyle: { color: BASELINE, width: 1 } },
        backgroundColor: '#ffffff',
        borderColor: GRID,
        textStyle: { color: INK, fontSize: 12 },
        formatter: (params: unknown) => {
          const p = (Array.isArray(params) ? params[0] : params) as AxisParam
          // 数值在前、加粗；名称在后、次要颜色（标签是本地生成的日期，不含外部文本）
          return `<strong style="font-size:14px">${format(p.value)}</strong>`
            + `<br/><span style="color:${INK_2}">${p.axisValueLabel} · ${props.seriesName}</span>`
        },
      },
      xAxis: {
        type: 'category',
        data: props.points.map((p) => p.label),
        boundaryGap: false,
        axisLine: { lineStyle: { color: BASELINE } },
        axisTick: { show: false },
        axisLabel: { color: MUTED, fontSize: 11, hideOverlap: true },
      },
      yAxis: {
        type: 'value',
        min: 0,
        max: props.kind === 'percent' ? 1 : undefined,
        interval: props.kind === 'percent' ? 0.25 : undefined,
        minInterval: props.kind === 'count' ? 1 : undefined,
        splitLine: { lineStyle: { color: GRID, width: 1, type: 'solid' } },
        axisLabel: { color: MUTED, fontSize: 11, formatter: (v: number) => format(v) },
      },
      series: [
        {
          type: 'line',
          name: props.seriesName,
          data: values,
          connectNulls: false,
          showSymbol: true,
          symbol: 'circle',
          symbolSize: (_value: unknown, params: { dataIndex: number }) => (isolated[params.dataIndex] ? 8 : 0),
          lineStyle: { color: SERIES, width: 2, cap: 'round', join: 'round' },
          itemStyle: { color: SERIES, borderColor: '#ffffff', borderWidth: 2 },
          emphasis: { focus: 'none', scale: false },
          markPoint: lastIndex >= 0
            ? {
                symbol: 'circle',
                symbolSize: 8,
                itemStyle: { color: SERIES, borderColor: '#ffffff', borderWidth: 2 },
                label: { show: true, position: 'right', color: INK, fontSize: 12, formatter: () => format(values[lastIndex]) },
                data: [{ coord: [lastIndex, values[lastIndex]] }],
              }
            : undefined,
        },
      ],
    },
    { notMerge: true },
  )
}

onMounted(() => {
  if (!el.value) {
    return
  }
  chart = init(el.value, undefined, { renderer: 'svg' })
  render()
  observer = new ResizeObserver(() => chart?.resize())
  observer.observe(el.value)
})

watch(() => [props.points, props.summary], render, { deep: true })

onBeforeUnmount(() => {
  observer?.disconnect()
  chart?.dispose()
  chart = null
})
</script>

<template>
  <div ref="el" class="trend-line" role="img" :aria-label="summary" />
</template>

<style scoped>
.trend-line {
  width: 100%;
  height: 200px;
}
</style>
