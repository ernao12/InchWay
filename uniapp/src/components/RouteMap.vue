<script setup lang="ts">
import { computed, getCurrentInstance, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'

/*
 * 路线地图：H5 用高德 JS API，小程序用微信自带的 map 组件（腾讯地图）。坐标都是 GCJ-02。
 * 地图只是辅助：路线的文字说明在页面里，读屏用户不看地图也能用。
 *
 * 视野只在三种情况下移动：规划出新路线（框住路线和各点）、点了片区（框住片区）、
 * 新选的点不在当前视野里（框住各点）。在地图上点选起终点时地图不跳。
 */
export interface MapPoint {
  id: number
  lng: number
  lat: number
  kind: 'from' | 'to' | 'event' | 'avoided'
  label: string
}

const props = defineProps<{
  routePath?: number[][] | null
  shortestPath?: number[][] | null
  points: MapPoint[]
  /** 把地图移到这个范围（[西, 南, 东, 北]），如试点片区；每次传入新数组都会移动 */
  focusBox?: number[] | null
}>()

const emit = defineEmits<{ (e: 'pick', p: { lng: number; lat: number }): void }>()

const COLORS: Record<MapPoint['kind'], string> = { from: '#1baf7a', to: '#d03b3b', event: '#e67e22', avoided: '#7a7a7a' }
/** 框选范围的最小跨度（约 200 米），只有一个点时不至于放到最大 */
const MIN_SPAN_LNG = 0.0024
const MIN_SPAN_LAT = 0.0018
const FIT_PADDING = [40, 40, 40, 40]
const MP_MARKER_SIZE = 22

// 地图状态（先声明：下面的 focusBox 监听是 immediate 的，setup 时就会用到）
const mapEl = ref<HTMLElement | null>(null)
const mapError = ref('')
// eslint-disable-next-line @typescript-eslint/no-explicit-any
let AMap: any = null
// eslint-disable-next-line @typescript-eslint/no-explicit-any
let map: any = null
// eslint-disable-next-line @typescript-eslint/no-explicit-any
let layer: any[] = []
// eslint-disable-next-line @typescript-eslint/no-explicit-any
let mpCtx: any = null
/** 地图还没就绪时要移到的范围，就绪后再移动 */
let pendingBounds: number[] | null = null
const instance = getCurrentInstance()
/** 小程序地图的初始中心，只用一次；之后的视野靠 includePoints 移动 */
const mpCenter = ref<{ lng: number; lat: number } | null>(null)

// ---------------------------------------------------------------- 视野（两端共用）
function pointCoords(): number[][] {
  return props.points.map((p) => [p.lng, p.lat])
}

function routeCoords(): number[][] {
  return [...(props.routePath ?? []), ...(props.shortestPath ?? []), ...pointCoords()]
}

/** 把这些坐标框进视野。 */
function fitTo(coords: number[][]): void {
  if (coords.length === 0) return
  let w = Infinity
  let s = Infinity
  let e = -Infinity
  let n = -Infinity
  for (const [lng, lat] of coords) {
    w = Math.min(w, lng)
    e = Math.max(e, lng)
    s = Math.min(s, lat)
    n = Math.max(n, lat)
  }
  if (e - w < MIN_SPAN_LNG) {
    const c = (w + e) / 2
    w = c - MIN_SPAN_LNG / 2
    e = c + MIN_SPAN_LNG / 2
  }
  if (n - s < MIN_SPAN_LAT) {
    const c = (s + n) / 2
    s = c - MIN_SPAN_LAT / 2
    n = c + MIN_SPAN_LAT / 2
  }
  applyBounds([w, s, e, n])
}

/** 有坐标不在当前视野里时才移动地图。 */
function ensureVisible(coords: number[][]): void {
  if (coords.length === 0) return
  const outside = (w: number, s: number, e: number, n: number) =>
    coords.some(([lng, lat]) => lng < w || lng > e || lat < s || lat > n)
  // #ifdef H5
  if (map) {
    const b = map.getBounds()
    const sw = b.getSouthWest()
    const ne = b.getNorthEast()
    if (outside(sw.getLng(), sw.getLat(), ne.getLng(), ne.getLat())) fitTo(coords)
  }
  // #endif
  // #ifdef MP-WEIXIN
  mpCtx?.getRegion({
    success: (r: { southwest: { longitude: number; latitude: number }; northeast: { longitude: number; latitude: number } }) => {
      if (outside(r.southwest.longitude, r.southwest.latitude, r.northeast.longitude, r.northeast.latitude)) fitTo(coords)
    },
  })
  // #endif
}

function applyBounds(box: number[]): void {
  const [w, s, e, n] = box
  // #ifdef H5
  if (!map) {
    pendingBounds = box
    return
  }
  // 直接跳到位，不做动画（后台标签页里动画帧不走）
  map.setBounds(new AMap.Bounds([w, s], [e, n]), true, FIT_PADDING)
  // #endif
  // #ifdef MP-WEIXIN
  if (!mpCtx) {
    pendingBounds = box
    return
  }
  mpCtx.includePoints({ points: [{ longitude: w, latitude: s }, { longitude: e, latitude: n }], padding: FIT_PADDING })
  // #endif
}

/** 地图就绪后的第一次定位：有路线框路线，否则用就绪前记下的范围。 */
function initialView(): void {
  const box = pendingBounds
  pendingBounds = null
  if (props.routePath?.length) {
    fitTo(routeCoords())
  } else if (box) {
    applyBounds(box)
  }
}

watch(
  () => [props.routePath, props.shortestPath],
  () => {
    redraw()
    if (props.routePath?.length) fitTo(routeCoords())
  },
)

watch(
  () => props.points,
  () => {
    redraw()
    if (!props.routePath?.length) ensureVisible(pointCoords())
  },
)

/** 起终点到路线两端的接驳段：起终点不在路网上时，路线从最近的路网节点开始和结束。 */
function connectors(): number[][][] {
  const path = props.routePath
  if (!path?.length) return []
  const lines: number[][][] = []
  const from = props.points.find((p) => p.kind === 'from')
  const to = props.points.find((p) => p.kind === 'to')
  if (from) lines.push([[from.lng, from.lat], path[0]])
  if (to) lines.push([path[path.length - 1], [to.lng, to.lat]])
  return lines.filter(([a, b]) => Math.abs(a[0] - b[0]) + Math.abs(a[1] - b[1]) > 1e-6)
}

watch(
  () => props.focusBox,
  (box) => {
    if (box) fitTo([[box[0], box[1]], [box[2], box[3]]])
  },
  { immediate: true },
)

// ---------------------------------------------------------------- 小程序：map 组件（标记和线是声明式的）
const mpPolyline = computed(() => {
  const lines = []
  for (const c of connectors()) {
    lines.push({ points: toMp(c), color: '#6B6A66CC', width: 3, dottedLine: true })
  }
  if (props.shortestPath?.length) {
    lines.push({ points: toMp(props.shortestPath), color: '#8A8A8ACC', width: 4, dottedLine: true })
  }
  if (props.routePath?.length) {
    lines.push({
      points: toMp(props.routePath), color: '#1C5CABFF', width: 7, borderColor: '#FFFFFFFF', borderWidth: 2, arrowLine: true,
    })
  }
  return lines
})

const mpMarkers = computed(() =>
  props.points.map((p) => ({
    id: p.id,
    longitude: p.lng,
    latitude: p.lat,
    iconPath: `/static/route/${p.kind}.png`,
    width: MP_MARKER_SIZE,
    height: MP_MARKER_SIZE,
    anchor: { x: 0.5, y: 0.5 },
    callout: { content: p.label, display: 'ALWAYS', fontSize: 12, padding: 4, borderRadius: 4 },
  })),
)

function toMp(path: number[][]): { longitude: number; latitude: number }[] {
  return path.map(([lng, lat]) => ({ longitude: lng, latitude: lat }))
}

function onMpTap(e: { detail: { longitude: number; latitude: number } }): void {
  emit('pick', { lng: e.detail.longitude, lat: e.detail.latitude })
}

// ---------------------------------------------------------------- H5：高德 JS API
/** 重画全部覆盖物（数量很少，整层重画最简单）。 */
function redraw(): void {
  if (!map) return
  map.remove(layer)
  layer = []
  for (const c of connectors()) {
    layer.push(new AMap.Polyline({ path: c, strokeColor: '#6b6a66', strokeWeight: 3, strokeStyle: 'dashed', zIndex: 50 }))
  }
  if (props.shortestPath?.length) {
    layer.push(new AMap.Polyline({ path: props.shortestPath, strokeColor: '#8a8a8a', strokeWeight: 4, strokeStyle: 'dashed', zIndex: 60 }))
  }
  if (props.routePath?.length) {
    layer.push(new AMap.Polyline({
      path: props.routePath, strokeColor: '#1c5cab', strokeWeight: 7, lineJoin: 'round', lineCap: 'round', showDir: true, zIndex: 70,
    }))
  }
  for (const p of props.points) {
    layer.push(new AMap.CircleMarker({
      center: [p.lng, p.lat], radius: 8, fillColor: COLORS[p.kind], fillOpacity: 1, strokeColor: '#ffffff', strokeWeight: 2,
      zIndex: 120, bubble: true,
    }))
    layer.push(new AMap.Text({
      text: p.label, position: [p.lng, p.lat], offset: new AMap.Pixel(12, -12), zIndex: 130, bubble: true,
      style: { 'font-size': '12px', padding: '1px 6px', border: '1px solid #333', 'border-radius': '4px' },
    }))
  }
  map.add(layer)
}

onMounted(async () => {
  // #ifdef H5
  try {
    const { loadAMap } = await import('../utils/amap')
    AMap = await loadAMap()
    map = new AMap.Map(mapEl.value, { zoom: 15, viewMode: '2D' })
    map.addControl(new AMap.Scale())
    map.addControl(new AMap.ToolBar({ position: 'RT' }))
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    map.on('click', (e: any) => emit('pick', { lng: e.lnglat.getLng(), lat: e.lnglat.getLat() }))
    redraw()
    initialView()
  } catch (e) {
    mapError.value = e instanceof Error ? e.message : String(e)
  }
  // #endif
  // #ifdef MP-WEIXIN
  if (pendingBounds) {
    const [w, s, e, n] = pendingBounds
    mpCenter.value = { lng: (w + e) / 2, lat: (s + n) / 2 }
  }
  await nextTick()
  mpCtx = uni.createMapContext('route-map', instance?.proxy)
  initialView()
  // #endif
})

onBeforeUnmount(() => {
  map?.destroy()
  map = null
  mpCtx = null
})
</script>

<template>
  <view class="route-map">
    <!-- #ifdef H5 -->
    <div ref="mapEl" class="canvas" role="region" aria-label="路线地图，路线的文字说明在地图下方" />
    <text v-if="mapError" class="map-error">{{ mapError }}</text>
    <!-- #endif -->
    <!-- #ifdef MP-WEIXIN -->
    <map
      id="route-map"
      class="canvas"
      :longitude="mpCenter?.lng ?? 116.69"
      :latitude="mpCenter?.lat ?? 39.855"
      :scale="16"
      :polyline="mpPolyline"
      :markers="mpMarkers"
      show-location
      @tap="onMpTap"
    />
    <!-- #endif -->
  </view>
</template>

<style lang="scss" scoped>
.route-map {
  position: relative;
  width: 100%;
}

.canvas {
  display: block;
  width: 100%;
  height: 320px;
  border-radius: 12px;
  overflow: hidden;
}

.map-error {
  display: block;
  padding: 8px 0;
  font-size: 13px;
  color: #b4231e;
}
</style>
