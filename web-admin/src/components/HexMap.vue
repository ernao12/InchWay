<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { fetchEventExtent } from '../api/admin'
import { ApiError, CODE_CANCELED } from '../api/http'
import { fetchHex } from '../api/stats'
import type { HexCell, HexView } from '../api/types'
import { AMAP_CRS, MAX_SPAN_DEG, boxOf, createMap, fitBox, viewBbox, whenReady, type AMapNamespace } from '../map/amap'

/*
 * 蜂窝聚合图层（FR-W06 热力图、规划 §7.3）：当前活事件（生效 + 疑似）按六边形格子聚合，服务端 ST_HexagonGrid 计算，
 * 前端只画多边形。色阶是单一色相（蓝）由浅到深的 5 级，阈值固定（不随视野里的最大值变化，拖动地图时颜色含义不变），
 * 已用 dataviz 校验脚本按有序色阶检查过（最浅一级对白底 2.11:1）。格子之间的白色描边是“表面间隙”，不是边框。
 * 每个格子悬停有提示；表格视图列出权重最高的格子，键盘和读屏用户从那里定位。
 * 底图用高德（GCJ-02），请求声明 crs=GCJ02（铁律 1）。
 */
const BINS = [
  { min: 0, label: '< 2', color: '#86b6ef' },
  { min: 2, label: '2–4', color: '#5598e7' },
  { min: 4, label: '4–8', color: '#2a78d6' },
  { min: 8, label: '8–16', color: '#1c5cab' },
  { min: 16, label: '≥ 16', color: '#104281' },
]
const TABLE_ROWS = 20
const FILL_OPACITY = 0.72

const mapEl = ref<HTMLDivElement | null>(null)
const view = shallowRef<HexView | null>(null)
const loading = ref(false)
const tooWide = ref(false)
const errorText = ref('')

let AMap: AMapNamespace = null
let map: AMapNamespace = null
let polygons: AMapNamespace[] = []
/** 悬停提示：整张图共用一个文字标注，跟着鼠标走 */
let tip: AMapNamespace = null
let disposed = false
let controller: AbortController | null = null
let debounceTimer: number | undefined

function binOf(weight: number): (typeof BINS)[number] {
  let bin = BINS[0]
  for (const b of BINS) {
    if (weight >= b.min) bin = b
  }
  return bin
}

/** 格子边长随缩放级别变：放大一级，边长减半；范围 25–3200 米。 */
function sizeForZoom(zoom: number): number {
  return Math.min(3200, Math.max(25, 200 * 2 ** (14 - Math.round(zoom))))
}

function sizeText(m: number): string {
  return m >= 1000 ? `${m / 1000} 公里` : `${m} 米`
}

function draw(v: HexView): void {
  if (!map) return
  map.remove(polygons)
  polygons = []
  tip?.hide()
  for (const cell of v.cells) {
    const polygon = new AMap.Polygon({
      path: cell.ring,
      strokeColor: '#ffffff',
      strokeWeight: 2,
      fillColor: binOf(cell.weight).color,
      fillOpacity: FILL_OPACITY,
      bubble: true,
    })
    const text = `${cell.count} 个活事件 · 风险权重 ${cell.weight.toFixed(1)}`
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    const showTip = (e: any) => {
      tip.setText(text)
      tip.setPosition(e.lnglat)
      tip.show()
    }
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    polygon.on('mouseover', (e: any) => {
      polygon.setOptions({ fillOpacity: 0.9, strokeColor: '#0b0b0b' })
      showTip(e)
    })
    polygon.on('mousemove', showTip)
    polygon.on('mouseout', () => {
      polygon.setOptions({ fillOpacity: FILL_OPACITY, strokeColor: '#ffffff' })
      tip.hide()
    })
    polygons.push(polygon)
  }
  map.add(polygons)
}

function clear(): void {
  map?.remove(polygons)
  polygons = []
  tip?.hide()
}

async function load(): Promise<void> {
  const m = map
  if (!m) {
    return
  }
  const bbox = viewBbox(m)
  controller?.abort()
  controller = null
  tooWide.value = bbox.east - bbox.west > MAX_SPAN_DEG || bbox.north - bbox.south > MAX_SPAN_DEG
  if (tooWide.value) {
    clear()
    view.value = null
    return
  }
  const c = new AbortController()
  controller = c
  loading.value = true
  try {
    const v = await fetchHex(bbox, sizeForZoom(m.getZoom()), AMAP_CRS, c.signal)
    view.value = v
    errorText.value = ''
    draw(v)
  } catch (e) {
    if (!(e instanceof ApiError && e.code === CODE_CANCELED)) {
      errorText.value = e instanceof Error ? e.message : String(e)
    }
  } finally {
    if (controller === c) {
      controller = null
      loading.value = false
    }
  }
}

function scheduleLoad(): void {
  window.clearTimeout(debounceTimer)
  debounceTimer = window.setTimeout(() => void load(), 250)
}

function locate(cell: HexCell): void {
  if (!map) return
  fitBox(AMap, map, boxOf(cell.ring), 24, 17)
  mapEl.value?.scrollIntoView({ block: 'nearest', behavior: 'smooth' })
}

/** 供看板的“刷新”按钮调用。 */
function refresh(): void {
  void load()
}
defineExpose({ refresh })

onMounted(async () => {
  const el = mapEl.value
  if (!el) {
    return
  }
  let created: { AMap: AMapNamespace; map: AMapNamespace }
  try {
    // 看板是长页面：滚轮留给页面滚动，地图用 +/− 按钮或双击缩放；方向键也留给页面，交互走表格视图
    created = await createMap(el, { scrollWheel: false, keyboard: false })
  } catch (e) {
    errorText.value = e instanceof Error ? e.message : String(e)
    return
  }
  if (disposed) {
    created.map.destroy()
    return
  }
  AMap = created.AMap
  const m = created.map
  map = m
  tip = new AMap.Text({
    text: '',
    anchor: 'bottom-center',
    offset: new AMap.Pixel(0, -10),
    zIndex: 200,
    bubble: true,
    style: {
      'font-size': '12px',
      padding: '2px 8px',
      border: '1px solid #c9c8c2',
      'border-radius': '4px',
      background: '#ffffff',
      color: '#0b0b0b',
      'pointer-events': 'none',
    },
  })
  tip.hide()
  m.add(tip)
  await whenReady(m)
  if (map !== m) {
    return
  }
  try {
    const ext = await fetchEventExtent(AMAP_CRS)
    if (map !== m) {
      return
    }
    if (ext) {
      fitBox(AMap, m, { west: ext.minLng, south: ext.minLat, east: ext.maxLng, north: ext.maxLat }, 32, 15)
    }
  } catch (e) {
    errorText.value = e instanceof Error ? e.message : String(e)
  }
  m.on('moveend', scheduleLoad)
  m.on('zoomend', scheduleLoad)
  scheduleLoad()
})

onBeforeUnmount(() => {
  disposed = true
  window.clearTimeout(debounceTimer)
  controller?.abort()
  map?.destroy()
  map = null
  polygons = []
})
</script>

<template>
  <div class="hex-map" :class="{ loading }">
    <!-- 地图里有缩放按钮，不能整体标成 role="img"（会把按钮藏起来）；说明放在读屏可见的文字里 -->
    <p class="sr-only">当前活事件的蜂窝聚合地图，各格子的数值见地图下方的表格视图。</p>
    <div ref="mapEl" class="map" />
    <p v-if="tooWide" class="notice" role="status">范围太大（经纬度跨度超过 1 度），请放大地图。</p>
    <p v-else-if="errorText" class="notice error" role="alert">{{ errorText }}</p>
    <div class="legend" aria-label="色阶图例">
      <span class="legend-title">风险权重（Σ 严重度 × 当前可信度）</span>
      <span v-for="b in BINS" :key="b.label" class="legend-item">
        <span class="swatch" :style="{ background: b.color }" aria-hidden="true" />{{ b.label }}
      </span>
      <span v-if="view" class="muted">格子边长 {{ sizeText(view.sizeM) }} · {{ view.cells.length }} 个格子有事件</span>
    </div>
    <details class="table-view">
      <summary>表格视图（权重最高的 {{ TABLE_ROWS }} 个格子）</summary>
      <p v-if="!view || view.cells.length === 0" class="muted">当前视野里没有活事件。</p>
      <table v-else>
        <thead>
          <tr>
            <th scope="col">排名</th>
            <th scope="col">活事件数</th>
            <th scope="col">风险权重</th>
            <th scope="col">色阶</th>
            <th scope="col"><span class="sr-only">操作</span></th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(cell, i) in view.cells.slice(0, TABLE_ROWS)" :key="`${cell.i},${cell.j}`">
            <td>{{ i + 1 }}</td>
            <td class="num">{{ cell.count }}</td>
            <td class="num">{{ cell.weight.toFixed(1) }}</td>
            <td>
              <span class="swatch" :style="{ background: binOf(cell.weight).color }" aria-hidden="true" />
              {{ binOf(cell.weight).label }}
            </td>
            <td><el-button link type="primary" @click="locate(cell)">在地图上定位</el-button></td>
          </tr>
        </tbody>
      </table>
    </details>
  </div>
</template>

<style scoped>
.hex-map {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.hex-map.loading .map {
  opacity: 0.7;
}

.map {
  height: 360px;
  border-radius: 4px;
  transition: opacity 0.15s;
}

.notice {
  margin: 0;
  font-size: 13px;
}

.notice.error {
  color: #b42318;
}

.legend {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 14px;
  font-size: 12px;
  color: #52514e;
}

.legend-title {
  color: #0b0b0b;
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.swatch {
  display: inline-block;
  width: 14px;
  height: 14px;
  border-radius: 3px;
  vertical-align: -2px;
}

.table-view summary {
  cursor: pointer;
  font-size: 13px;
}

.table-view table {
  width: 100%;
  margin-top: 6px;
  border-collapse: collapse;
  font-size: 13px;
}

.table-view th,
.table-view td {
  padding: 4px 8px;
  border-bottom: 1px solid #e1e0d9;
  text-align: left;
}

.num {
  font-variant-numeric: tabular-nums;
}

.muted {
  color: var(--iw-muted);
}
</style>
