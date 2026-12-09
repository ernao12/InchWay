<script setup lang="ts">
import { computed, getCurrentInstance, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { severityColor, severityLevel } from '../utils/labels'

/*
 * 路线地图：H5 用高德 JS API，小程序用微信自带的 map 组件（腾讯地图）。坐标都是 GCJ-02。
 * 地图只是辅助：路线的文字说明在页面里，读屏用户不看地图也能用。首页的附近障碍也用它（active 实心、pending 空心）。
 *
 * 视野只在三种情况下移动：规划出新路线（框住路线和各点）、点了片区（框住片区）、
 * 新选的点不在当前视野里（框住各点）。在地图上点选起终点时地图不跳。
 */
export interface MapPoint {
  id: number
  lng: number
  lat: number
  /** active / pending：附近障碍里的生效事件（实心）和待确认事件（空心），规划 §6.2.4 */
  kind: 'from' | 'to' | 'event' | 'avoided' | 'active' | 'pending'
  label: string
  /** 事件的严重度：给了就按严重度色阶上色（小程序换成同色的图标）；文字标签里另有级数和状态，不只靠颜色区分 */
  severity?: number
}

const props = defineProps<{
  routePath?: number[][] | null
  shortestPath?: number[][] | null
  points: MapPoint[]
  /** 把地图移到这个范围（[西, 南, 东, 北]），如试点片区；每次传入新数组都会移动 */
  focusBox?: number[] | null
  /** 地图区域的读屏说明 */
  ariaLabel?: string
  /** 定位精度圈（半径单位米），随手拍核对位置时画 */
  circle?: { lng: number; lat: number; radius: number } | null
}>()

const emit = defineEmits<{
  (e: 'pick', p: { lng: number; lat: number }): void
  /** 点了某个标记（参数是 MapPoint.id） */
  (e: 'select', id: number): void
}>()

const COLORS: Record<MapPoint['kind'], string> = {
  from: '#1baf7a', to: '#d03b3b', event: '#e67e22', avoided: '#7a7a7a', active: '#e67e22', pending: '#e67e22',
}
/** 小程序标记图标（src/static/route/）。附近障碍按严重度档位取：生效 active-red.png 实心，待确认 pending-red.png 空心 */
function mpIcon(p: MapPoint): string {
  if ((p.kind === 'active' || p.kind === 'pending') && p.severity != null) return `${p.kind}-${severityLevel(p.severity)}`
  return p.kind === 'active' || p.kind === 'pending' ? 'event' : p.kind
}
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
/** 地图还没就绪（或 H5 页面被隐藏、容器量不出尺寸）时要移到的范围，就绪或重新显示后再移动 */
let pendingBounds: number[] | null = null
/** H5：盯着地图容器的尺寸，见 onContainerResize */
let resizeObserver: ResizeObserver | null = null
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
  if (!map || !containerVisible()) {
    pendingBounds = box
    return
  }
  // 高德按它记下的容器尺寸算缩放级别：尺寸还是 0×0 时先重新量一次，否则会缩到全市级别
  const size = map.getSize()
  if (!size.getWidth() || !size.getHeight()) map.resize()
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

// #ifdef H5
function containerVisible(): boolean {
  const rect = mapEl.value?.getBoundingClientRect()
  return !!rect && rect.width > 0 && rect.height > 0
}

/**
 * H5：uni-app 打开新页面时，上一页只是 display:none。高德地图这时量到 0×0，页面回来后不会自己恢复，
 * 地图一片空白、框选范围也缩到全市级别。所以容器重新有了尺寸就让它再量一次，并补上隐藏期间没能移到位的范围。
 */
function onContainerResize(): void {
  if (!map || !containerVisible()) return
  map.resize()
  if (pendingBounds) {
    const box = pendingBounds
    pendingBounds = null
    applyBounds(box)
  }
}
// #endif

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

watch(() => props.circle, () => redraw())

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
    iconPath: `/static/route/${mpIcon(p)}.png`,
    width: MP_MARKER_SIZE,
    height: MP_MARKER_SIZE,
    anchor: { x: 0.5, y: 0.5 },
    callout: { content: p.label, display: 'ALWAYS', fontSize: 12, padding: 4, borderRadius: 4 },
  })),
)

const mpCircles = computed(() => {
  const c = props.circle
  return c
    ? [{ longitude: c.lng, latitude: c.lat, radius: c.radius, color: '#1C5CABCC', fillColor: '#1C5CAB22', strokeWidth: 1 }]
    : []
})

function toMp(path: number[][]): { longitude: number; latitude: number }[] {
  return path.map(([lng, lat]) => ({ longitude: lng, latitude: lat }))
}

function onMpTap(e: { detail: { longitude: number; latitude: number } }): void {
  emit('pick', { lng: e.detail.longitude, lat: e.detail.latitude })
}

function onMpMarkerTap(e: { detail: { markerId: number } }): void {
  emit('select', e.detail.markerId)
}

// ---------------------------------------------------------------- H5：高德 JS API
/** 重画全部覆盖物（数量很少，整层重画最简单）。 */
function redraw(): void {
  if (!map) return
  map.remove(layer)
  layer = []
  if (props.circle) {
    // bubble：点在精度圈里也要传到地图上，才能在圈内点选校正位置
    layer.push(new AMap.Circle({
      center: [props.circle.lng, props.circle.lat], radius: props.circle.radius, strokeColor: '#1c5cab', strokeOpacity: 0.8,
      strokeWeight: 1, fillColor: '#1c5cab', fillOpacity: 0.13, zIndex: 40, bubble: true,
    }))
  }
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
    const color = p.severity != null ? severityColor(p.severity) : COLORS[p.kind]
    const hollow = p.kind === 'pending'
    const dot = new AMap.CircleMarker({
      center: [p.lng, p.lat], radius: 8, fillColor: hollow ? '#ffffff' : color, fillOpacity: 1,
      strokeColor: hollow ? color : '#ffffff', strokeWeight: hollow ? 3 : 2, zIndex: 120, bubble: true, cursor: 'pointer',
    })
    const text = new AMap.Text({
      text: p.label, position: [p.lng, p.lat], offset: new AMap.Pixel(12, -12), zIndex: 130, bubble: true,
      style: { 'font-size': '12px', padding: '1px 6px', border: '1px solid #333', 'border-radius': '4px' },
    })
    dot.on('click', () => emit('select', p.id))
    text.on('click', () => emit('select', p.id))
    layer.push(dot, text)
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
    if (mapEl.value && typeof ResizeObserver !== 'undefined') {
      resizeObserver = new ResizeObserver(onContainerResize)
      resizeObserver.observe(mapEl.value)
    }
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
  resizeObserver?.disconnect()
  resizeObserver = null
  map?.destroy()
  map = null
  mpCtx = null
})
</script>

<template>
  <view class="route-map">
    <!-- #ifdef H5 -->
    <div ref="mapEl" class="canvas" role="region" :aria-label="ariaLabel ?? '路线地图，路线的文字说明在地图下方'" />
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
      :circles="mpCircles"
      show-location
      @tap="onMpTap"
      @markertap="onMpMarkerTap"
      @callouttap="onMpMarkerTap"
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
