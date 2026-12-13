<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { fetchNetwork } from '../api/network'
import type { NetworkData, NetworkEdge } from '../api/types'
import { AMAP_CRS, loadAMap, type AMapNamespace } from '../map/amap'

/*
 * 试点路网（规划 §7.3 地图图层“试点路网”，v1.28）：高德底图（标准 / 卫星），边按类型和来源着色，标出地铁出入口和站厅。
 * 用途：核对从 OSM 生成的路网（补的连接线、缺的人行横道、校内没画的路），演示时说明路线为什么这样走。
 * 地图之外右栏给出同样的信息（统计、出入口、连接线、选中边的属性），读屏用户不看地图也能用。
 */
const TYPE_LABEL: Record<string, string> = {
  SIDEWALK: '人行道', CROSSING: '过街', CURB_RAMP: '缘石坡道', RAMP: '坡道',
  STAIRS: '台阶', ELEVATOR: '电梯', ESCALATOR: '扶梯', FOOTWAY: '步行道',
}
const ORIGIN_LABEL: Record<string, string> = {
  OSM: 'OSM 地图数据', GAP: '补缺口的连接线', STATION: '车站建模', MANUAL: '人工核实',
}
const VERTICAL = ['STAIRS', 'ELEVATOR', 'ESCALATOR']

const data = shallowRef<NetworkData | null>(null)
const zone = ref('')
const satellite = ref(true)
const loading = ref(false)
const errorText = ref('')
const selected = ref<NetworkEdge | null>(null)
const mapEl = ref<HTMLDivElement | null>(null)

let AMap: AMapNamespace = null
let map: AMapNamespace = null
let satLayer: AMapNamespace = null
let roadNetLayer: AMapNamespace = null
let overlays: AMapNamespace[] = []
const lineById = new Map<number, AMapNamespace>()

const zones = computed(() => data.value?.zones ?? [])
const edges = computed(() => (data.value?.edges ?? []).filter((e) => !zone.value || e.zone === zone.value))
const nodes = computed(() => (data.value?.nodes ?? []).filter((n) => !zone.value || n.zone === zone.value))
const entrances = computed(() =>
  nodes.value.filter((n) => n.type === 'METRO_ENTRANCE').sort((a, b) => (a.entranceCode ?? '').localeCompare(b.entranceCode ?? '')),
)
const supplements = computed(() => edges.value.filter((e) => e.origin === 'GAP' || e.origin === 'MANUAL'))
const closures = computed(() => edges.value.filter((e) => e.closureNote))
const totalKm = computed(() => edges.value.reduce((s, e) => s + e.lengthM, 0) / 1000)
const byType = computed(() => countBy(edges.value.map((e) => TYPE_LABEL[e.type] ?? e.type)))
const byOrigin = computed(() => countBy(edges.value.map((e) => ORIGIN_LABEL[e.origin ?? ''] ?? '未标注')))

function countBy(keys: string[]): [string, number][] {
  const m = new Map<string, number>()
  keys.forEach((k) => m.set(k, (m.get(k) ?? 0) + 1))
  return [...m.entries()].sort((a, b) => b[1] - a[1])
}

/** 卫星图上用浅色线，标准底图上用深色线；补的连接线虚线橙色，人工核实的蓝色，封闭的红色虚线。 */
function edgeStyle(e: NetworkEdge): Record<string, unknown> {
  if (e.closureNote) return { strokeColor: '#ff5a5a', strokeWeight: 6, strokeStyle: 'dashed' }
  if (e.origin === 'GAP') return { strokeColor: '#ff9f1c', strokeWeight: 5, strokeStyle: 'dashed' }
  if (e.origin === 'MANUAL') return { strokeColor: '#3d9bff', strokeWeight: 6, strokeStyle: 'solid' }
  if (VERTICAL.includes(e.type)) return { strokeColor: '#c77dff', strokeWeight: 5, strokeStyle: 'solid' }
  if (e.type === 'CROSSING') return { strokeColor: '#2ee6a6', strokeWeight: 5, strokeStyle: 'solid' }
  return { strokeColor: satellite.value ? '#ffffff' : '#3d3c39', strokeWeight: 3, strokeStyle: 'solid' }
}

async function load(): Promise<void> {
  loading.value = true
  try {
    data.value = await fetchNetwork(AMAP_CRS)
    if (!zone.value && data.value.zones.length > 0) {
      // 默认看花庄站片区（有出入口，最能看出问题），没有就看第一个
      zone.value = data.value.zones.find((z) => z.code === 'HUAZHUANG')?.code ?? data.value.zones[0].code
    }
    errorText.value = ''
    render(true)
  } catch (e) {
    errorText.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

function render(fit: boolean): void {
  if (!map || !data.value) return
  map.remove(overlays)
  overlays = []
  lineById.clear()
  for (const z of zones.value.filter((z) => !zone.value || z.code === zone.value)) {
    overlays.push(new AMap.Polygon({
      path: z.ring, strokeColor: '#ffd166', strokeWeight: 2, strokeStyle: 'dashed', fillOpacity: 0, bubble: true,
    }))
  }
  for (const e of edges.value) {
    const line = new AMap.Polyline({ path: e.path, ...edgeStyle(e), lineJoin: 'round', lineCap: 'round', cursor: 'pointer' })
    line.on('click', () => {
      selected.value = e
    })
    lineById.set(e.id, line)
    overlays.push(line)
  }
  for (const n of nodes.value) {
    const hall = n.type === 'STATION_HALL'
    overlays.push(new AMap.CircleMarker({
      center: [n.lng, n.lat], radius: hall ? 8 : 7, fillColor: hall ? '#111111' : '#e63946', fillOpacity: 1,
      strokeColor: '#ffffff', strokeWeight: 2, zIndex: 120,
    }))
    overlays.push(new AMap.Text({
      text: hall ? '站厅' : `${n.entranceCode} 口`, position: [n.lng, n.lat], offset: new AMap.Pixel(10, -14), zIndex: 130,
      style: { 'font-size': '13px', 'font-weight': '600', padding: '1px 6px', border: '1px solid #111', 'border-radius': '4px' },
    }))
  }
  map.add(overlays)
  if (fit && overlays.length > 0) {
    // 直接跳到位，不做动画：后台标签页里动画帧不走，带动画的定位会停在半路
    map.setFitView(overlays, true, [60, 60, 60, 60])
  }
}

/** 等地图初始化完再定视野（太早调 setFitView 不生效）；最多等 3 秒，免得 complete 事件没来就一直等。 */
function whenReady(m: AMapNamespace, timeoutMs = 3000): Promise<void> {
  return new Promise((resolve) => {
    const timer = setTimeout(resolve, timeoutMs)
    m.on('complete', () => {
      clearTimeout(timer)
      resolve()
    })
  })
}

function applyBase(): void {
  if (!map) return
  if (satellite.value) {
    map.add([satLayer, roadNetLayer])
  } else {
    map.remove([satLayer, roadNetLayer])
  }
}

/** 地图放大到某个点（出入口、站厅），方便对着卫星图看。 */
function focusPoint(lng: number, lat: number): void {
  map?.setZoomAndCenter(19, [lng, lat], true)
}

/** 地图定位到某条边并选中它。 */
function focusEdge(e: NetworkEdge): void {
  selected.value = e
  const line = lineById.get(e.id)
  if (line && map) {
    map.setFitView([line], true, [120, 120, 120, 120], 19)
  }
}

function fmt(v: number | null | undefined, unit: string, digits = 1): string {
  return v === null || v === undefined ? '—' : `${v.toFixed(digits)} ${unit}`
}

function yesNo(v: boolean | null | undefined): string {
  return v === null || v === undefined ? '不清楚' : v ? '有' : '没有'
}

watch(zone, () => {
  selected.value = null
  render(true)
})
watch(satellite, () => {
  applyBase()
  render(false)
})

onMounted(async () => {
  try {
    AMap = await loadAMap()
    map = new AMap.Map(mapEl.value, { zoom: 16, viewMode: '2D' })
    map.addControl(new AMap.Scale())
    map.addControl(new AMap.ToolBar({ position: 'RT' }))
    satLayer = new AMap.TileLayer.Satellite()
    roadNetLayer = new AMap.TileLayer.RoadNet()
    applyBase()
    await whenReady(map)
  } catch (e) {
    errorText.value = e instanceof Error ? e.message : String(e)
  }
  await load()
})

onBeforeUnmount(() => {
  map?.destroy()
  map = null
})
</script>

<template>
  <section class="network">
    <div class="toolbar">
      <el-radio-group v-model="zone" size="small" aria-label="选择片区">
        <el-radio-button v-for="z in zones" :key="z.code" :value="z.code">{{ z.name }}</el-radio-button>
      </el-radio-group>
      <el-switch v-model="satellite" active-text="卫星图" inactive-text="标准地图" aria-label="底图切换" />
      <el-button size="small" :loading="loading" @click="load">刷新</el-button>
      <span class="muted">{{ edges.length }} 条边 · {{ totalKm.toFixed(1) }} 公里</span>
    </div>
    <el-alert v-if="errorText" :title="errorText" type="error" show-icon :closable="false" />

    <div class="body">
      <div ref="mapEl" class="map" role="region"
           aria-label="试点路网地图：边按类型和来源着色，红点是地铁出入口，黑点是站厅；右栏有同样的信息" />

      <aside class="side" aria-label="路网信息">
        <div class="legend" aria-hidden="true">
          <span><i class="sw osm" />OSM 道路</span>
          <span><i class="sw gap" />补的连接线</span>
          <span><i class="sw manual" />人工核实</span>
          <span><i class="sw vertical" />楼梯 / 电梯</span>
          <span><i class="sw crossing" />过街</span>
          <span><i class="sw closed" />人工封闭</span>
        </div>

        <h3>统计</h3>
        <p class="stat">
          <span v-for="[k, n] in byType" :key="k">{{ k }} {{ n }}</span>
        </p>
        <p class="stat muted">
          <span v-for="[k, n] in byOrigin" :key="k">{{ k }} {{ n }}</span>
        </p>

        <template v-if="entrances.length">
          <h3>地铁出入口</h3>
          <ul class="list">
            <li v-for="n in entrances" :key="n.id">
              <el-button link type="primary" @click="focusPoint(n.lng, n.lat)">{{ n.stationName }} {{ n.entranceCode }} 口</el-button>
            </li>
          </ul>
        </template>

        <template v-if="closures.length">
          <h3>人工封闭</h3>
          <ul class="list">
            <li v-for="e in closures" :key="e.id">
              <el-button link type="primary" @click="focusEdge(e)">{{ TYPE_LABEL[e.type] ?? e.type }} #{{ e.id }}</el-button>
              {{ e.closureNote }}
            </li>
          </ul>
        </template>

        <h3>补的连接（{{ supplements.length }}）</h3>
        <p v-if="!supplements.length" class="muted">没有</p>
        <ul v-else class="list">
          <li v-for="e in supplements" :key="e.id">
            <el-button link type="primary" @click="focusEdge(e)">#{{ e.id }}</el-button>
            {{ ORIGIN_LABEL[e.origin ?? ''] }} · {{ e.lengthM.toFixed(0) }} 米
          </li>
        </ul>

        <h3>选中的边</h3>
        <p v-if="!selected" class="muted">点地图上的线查看属性</p>
        <dl v-else class="props">
          <dt>编号</dt><dd>{{ selected.id }}</dd>
          <dt>类型</dt><dd>{{ TYPE_LABEL[selected.type] ?? selected.type }}</dd>
          <dt>来源</dt><dd>{{ ORIGIN_LABEL[selected.origin ?? ''] ?? '未标注' }}</dd>
          <dt>长度</dt><dd>{{ fmt(selected.lengthM, '米', 0) }}</dd>
          <dt>坡度</dt><dd>{{ fmt(selected.slopePct, '%') }}</dd>
          <dt>净宽</dt><dd>{{ fmt(selected.widthM, '米') }}</dd>
          <dt>盲道</dt><dd>{{ selected.tactile ? '有' : '没有标注' }}</dd>
          <dt>路缘高差</dt><dd>{{ fmt(selected.kerbHeightCm, '厘米', 0) }}</dd>
          <template v-if="selected.type === 'CROSSING'">
            <dt>信号灯</dt><dd>{{ yesNo(selected.signal) }}</dd>
            <dt>提示音</dt><dd>{{ yesNo(selected.audibleSignal) }}</dd>
          </template>
          <template v-if="selected.closureNote">
            <dt>封闭原因</dt><dd>{{ selected.closureNote }}</dd>
          </template>
        </dl>

        <p class="note">路网数据 © OpenStreetMap contributors（ODbL）；底图 © 高德地图。</p>
      </aside>
    </div>
  </section>
</template>

<style scoped>
.network {
  display: flex;
  flex-direction: column;
  gap: 12px;
  height: 100%;
}

.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}

.body {
  display: flex;
  flex: 1;
  gap: 12px;
  min-height: 560px;
}

.map {
  flex: 1;
  min-width: 0;
  min-height: 560px;
  border: 1px solid var(--iw-border);
  border-radius: 6px;
}

.side {
  width: 300px;
  flex-shrink: 0;
  overflow-y: auto;
  padding: 8px 14px 14px;
  background: #fff;
  border: 1px solid var(--iw-border);
  border-radius: 6px;
}

.side h3 {
  margin: 14px 0 6px;
  font-size: 14px;
}

.legend {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 6px 10px;
  font-size: 12px;
}

.legend span {
  display: flex;
  align-items: center;
  gap: 6px;
}

.sw {
  display: inline-block;
  width: 22px;
  height: 0;
  border-top: 4px solid;
}

.sw.osm { border-color: #3d3c39; }
.sw.gap { border-color: #ff9f1c; border-top-style: dashed; }
.sw.manual { border-color: #3d9bff; }
.sw.vertical { border-color: #c77dff; }
.sw.crossing { border-color: #2ee6a6; }
.sw.closed { border-color: #ff5a5a; border-top-style: dashed; }

.stat {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 12px;
  margin: 0 0 4px;
  font-size: 13px;
}

.list {
  margin: 0;
  padding-left: 18px;
  font-size: 13px;
  line-height: 1.8;
}

.props {
  display: grid;
  grid-template-columns: 72px 1fr;
  gap: 4px 8px;
  margin: 0;
  font-size: 13px;
}

.props dt {
  color: var(--iw-muted);
}

.props dd {
  margin: 0;
}

.muted {
  color: var(--iw-muted);
}

.note {
  margin: 16px 0 0;
  font-size: 12px;
  color: var(--iw-muted);
}

@media (max-width: 900px) {
  .body {
    flex-direction: column;
  }

  .side {
    width: auto;
  }
}
</style>
