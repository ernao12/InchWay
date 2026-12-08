<script setup lang="ts">
import { ElMessage } from 'element-plus'
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useDemoClockStore } from '../stores/demoClock'
import { fetchEventExtent, fetchEventsInViewport } from '../api/admin'
import { ApiError, CODE_CANCELED } from '../api/http'
import type { Crs, EventExtent, MapEvent } from '../api/types'
import { SIZE as MARKER_SIZE, markerSvg } from '../map/markers'
import { AMAP_CRS, MAX_SPAN_DEG, createMap, fitBox, viewBbox, whenReady, type AMapNamespace } from '../map/amap'
import { escapeHtml, formatClock, formatPercent, formatTime } from '../utils/format'
import { CATEGORY_LABEL, STATUS_LABEL, severityText } from '../utils/labels'

/*
 * 障碍事件地图（FR-W02）：点位按严重度、状态、大类筛选，点击看详情；右侧列表与地图内容相同，方便键盘和读屏用户。
 * 底图用高德（GCJ-02），请求声明 crs=GCJ02，坐标转换由后端在 API 边界完成（铁律 1）。
 * 地址栏里的 lat、lng（从事件详情、看板跳过来时带的）也是 GCJ-02。
 */
const CRS: Crs = AMAP_CRS
/** 与后端一致：最多返回 1000 条。 */
const MAX_ROWS = 1000
/** 可信度随时间衰减，后端按请求时刻现算，所以定时刷新。 */
const REFRESH_MS = 30_000
/** 演示时钟加速时改为 3 秒刷新一次，衰减过程看得见（FR-W11）。 */
const FAST_REFRESH_MS = 3_000
/** 上次的视野。换高德底图后坐标系变了，换了个键，不读以前存的 WGS-84 视野。 */
const VIEW_KEY = 'inchway.admin.mapView.gcj02'
const Z_MARKER = 100
const Z_SELECTED = 130

const SEVERITIES = [1, 2, 3, 4, 5]

const route = useRoute()
const router = useRouter()
const demo = useDemoClockStore()
const refreshMs = computed(() => (demo.accelerated ? FAST_REFRESH_MS : REFRESH_MS))
const CATEGORIES = Object.keys(CATEGORY_LABEL)

const mapEl = ref<HTMLDivElement | null>(null)
const mapError = ref('')
let AMap: AMapNamespace = null
let map: AMapNamespace = null
let infoWindow: AMapNamespace = null
/** 信息窗口正在显示的事件 */
let openId: number | null = null
let disposed = false
const markers = new Map<number, AMapNamespace>()
/** 每个点的图标元素：样式变了只改它的内容，不换元素，键盘焦点不会丢 */
const markerEls = new Map<number, HTMLElement>()
const iconKeys = new Map<number, string>()
const byId = new Map<number, MapEvent>()

const events = shallowRef<MapEvent[]>([])
const loading = ref(false)
const tooWide = ref(false)
const errorText = ref('')
const lastLoadedAt = ref('')
const autoRefresh = ref(true)
const selectedId = ref<number | null>(null)

const statusFilter = ref<string[]>(['ACTIVE', 'PENDING'])
const severityFilter = ref<number[]>([...SEVERITIES])
const categoryFilter = ref<string[]>([...CATEGORIES])

const filtered = computed(() =>
  events.value.filter(
    (e) =>
      statusFilter.value.includes(e.status) &&
      severityFilter.value.includes(e.severity) &&
      categoryFilter.value.includes(e.category),
  ),
)

const summary = computed(() => {
  if (tooWide.value) {
    return '范围太大，没有加载事件，请放大地图'
  }
  const all = events.value
  const active = all.filter((e) => e.status === 'ACTIVE').length
  return `可视范围内 ${all.length} 个事件（生效 ${active}、待确认 ${all.length - active}），筛选后显示 ${filtered.value.length} 个`
})

const legendShapes = CATEGORIES.map((code) => ({
  key: code,
  text: `${code} ${CATEGORY_LABEL[code]}`,
  svg: markerSvg({ category: code, severity: 1, pending: false }),
}))
const legendSeverity = [
  { key: 's12', text: '1–2 级', svg: markerSvg({ category: 'A', severity: 1, pending: false }) },
  { key: 's3', text: severityText(3), svg: markerSvg({ category: 'A', severity: 3, pending: false }) },
  { key: 's4', text: severityText(4), svg: markerSvg({ category: 'A', severity: 4, pending: false }) },
  { key: 's5', text: severityText(5), svg: markerSvg({ category: 'A', severity: 5, pending: false }) },
]
const legendStatus = [
  { key: 'active', text: '生效（实心）', svg: markerSvg({ category: 'A', severity: 4, pending: false }) },
  { key: 'pending', text: '待确认（半透明虚线）', svg: markerSvg({ category: 'A', severity: 4, pending: true }) },
  {
    key: 'recurrence',
    text: '反复点位（数字为复发次数）',
    svg: markerSvg({ category: 'A', severity: 4, pending: false, recurrenceCount: 2 }),
  },
]

function rowIcon(ev: MapEvent): string {
  return markerSvg({
    category: ev.category,
    severity: ev.severity,
    pending: ev.status === 'PENDING',
    recurrenceCount: ev.recurrenceCount,
  })
}

function markerTitle(ev: MapEvent): string {
  return `${ev.typeCode} ${ev.typeName}，${STATUS_LABEL[ev.status] ?? ev.status}，${severityText(ev.severity)}`
}

function popupHtml(ev: MapEvent): string {
  const recurrence = ev.recurrenceCount >= 2 ? `<li>反复点位：该位置已复发 ${ev.recurrenceCount} 次</li>` : ''
  return (
    `<div class="iw-popup"><strong>${escapeHtml(ev.typeCode)} ${escapeHtml(ev.typeName)}</strong><ul>` +
    `<li>状态：${escapeHtml(STATUS_LABEL[ev.status] ?? ev.status)}</li>` +
    `<li>严重度：${severityText(ev.severity)}</li>` +
    `<li>当前可信度：${formatPercent(ev.credibility)}</li>` +
    `<li>独立上报：${ev.reporterCount} 人</li>` +
    recurrence +
    `<li>首次发现：${formatTime(ev.firstSeenAt)}</li>` +
    `<li>最近证据：${formatTime(ev.lastEvidenceAt)}</li>` +
    `</ul><small>事件 #${ev.id} · 时间为北京时间</small>` +
    `<p><a href="/events/${ev.id}" data-event-id="${ev.id}">查看可信度时间线</a></p></div>`
  )
}

/** 信息窗口的内容；里面的“查看可信度时间线”走前端路由。popupHtml 已转义接口返回的文字。 */
function infoContent(ev: MapEvent): HTMLElement {
  const el = document.createElement('div')
  el.innerHTML = popupHtml(ev)
  const id = ev.id
  el.querySelector<HTMLAnchorElement>('a[data-event-id]')?.addEventListener('click', (e) => {
    e.preventDefault()
    void router.push({ name: 'event-detail', params: { id: String(id) } })
  })
  return el
}

/** 画图标：SVG 只拼接常量和数字；title 和 aria-label 用属性赋值，不经过 HTML 解析。 */
function paintMarker(el: HTMLElement, ev: MapEvent, selected: boolean): void {
  el.innerHTML = markerSvg({
    category: ev.category,
    severity: ev.severity,
    pending: ev.status === 'PENDING',
    recurrenceCount: ev.recurrenceCount,
    selected,
  })
  el.title = markerTitle(ev)
  el.setAttribute('aria-label', selected ? `${markerTitle(ev)}，已选中` : markerTitle(ev))
}

/** 事件点放在可聚焦的元素里，按回车或空格也能打开详情（右侧列表是完整的替代）。 */
function markerElement(ev: MapEvent, selected: boolean): HTMLElement {
  const el = document.createElement('div')
  el.className = 'iw-marker'
  el.tabIndex = 0
  el.setAttribute('role', 'button')
  paintMarker(el, ev, selected)
  const id = ev.id
  el.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' || e.key === ' ') {
      e.preventDefault()
      openInfo(id)
    }
  })
  return el
}

function openInfo(id: number): void {
  const ev = byId.get(id)
  if (!map || !infoWindow || !ev) {
    return
  }
  selectedId.value = id
  infoWindow.setContent(infoContent(ev))
  infoWindow.open(map, [ev.lng, ev.lat])
  // 打开前一个窗口时可能先触发一次 close，所以在 open 之后再记
  openId = id
}

/** 按筛选结果增量更新：保留已有的点，只在样式变化时重画图标；打开着的信息窗口跟着刷新内容。 */
function renderMarkers(): void {
  if (!map) {
    return
  }
  const list = filtered.value
  const keep = new Set(list.map((e) => e.id))
  const gone: AMapNamespace[] = []
  for (const [id, marker] of markers) {
    if (!keep.has(id)) {
      gone.push(marker)
      markers.delete(id)
      markerEls.delete(id)
      iconKeys.delete(id)
    }
  }
  if (gone.length > 0) {
    map.remove(gone)
  }
  byId.clear()
  const added: AMapNamespace[] = []
  for (const ev of list) {
    byId.set(ev.id, ev)
    const selected = ev.id === selectedId.value
    const key = [ev.typeCode, ev.typeName, ev.category, ev.severity, ev.status, ev.recurrenceCount, selected].join('|')
    const existing = markers.get(ev.id)
    if (existing) {
      existing.setPosition([ev.lng, ev.lat])
      if (iconKeys.get(ev.id) !== key) {
        const el = markerEls.get(ev.id)
        if (el) paintMarker(el, ev, selected)
        existing.setzIndex(selected ? Z_SELECTED : Z_MARKER)
        iconKeys.set(ev.id, key)
      }
      continue
    }
    const el = markerElement(ev, selected)
    const marker = new AMap.Marker({
      position: [ev.lng, ev.lat],
      content: el,
      anchor: 'center',
      zIndex: selected ? Z_SELECTED : Z_MARKER,
    })
    const id = ev.id
    marker.on('click', () => openInfo(id))
    added.push(marker)
    markers.set(id, marker)
    markerEls.set(id, el)
    iconKeys.set(id, key)
  }
  if (added.length > 0) {
    map.add(added)
  }
  if (openId !== null && infoWindow) {
    const ev = byId.get(openId)
    if (ev) {
      infoWindow.setContent(infoContent(ev))
      infoWindow.setPosition([ev.lng, ev.lat])
    } else {
      infoWindow.close()
    }
  }
}

watch([filtered, selectedId], renderMarkers)

let controller: AbortController | null = null
let debounceTimer: number | undefined
let refreshTimer: number | undefined

async function load(): Promise<void> {
  if (!map) {
    return
  }
  const bbox = viewBbox(map)
  controller?.abort()
  controller = null
  tooWide.value = bbox.east - bbox.west > MAX_SPAN_DEG || bbox.north - bbox.south > MAX_SPAN_DEG
  if (tooWide.value) {
    events.value = []
    errorText.value = ''
    loading.value = false
    return
  }
  const c = new AbortController()
  controller = c
  loading.value = true
  try {
    events.value = await fetchEventsInViewport(bbox, CRS, c.signal)
    errorText.value = ''
    lastLoadedAt.value = formatClock(new Date())
  } catch (e) {
    if (e instanceof ApiError && e.code === CODE_CANCELED) {
      return
    }
    errorText.value = e instanceof Error ? e.message : String(e)
  } finally {
    if (controller === c) {
      controller = null
      loading.value = false
    }
  }
}

function scheduleLoad(): void {
  window.clearTimeout(debounceTimer)
  debounceTimer = window.setTimeout(() => void load(), 300)
}

function restartAutoRefresh(): void {
  window.clearInterval(refreshTimer)
  refreshTimer = undefined
  if (autoRefresh.value) {
    refreshTimer = window.setInterval(() => {
      if (!document.hidden) {
        void load()
      }
    }, refreshMs.value)
  }
}

watch([autoRefresh, refreshMs], restartAutoRefresh)

async function loadExtent(): Promise<EventExtent | null> {
  try {
    return await fetchEventExtent(CRS)
  } catch (e) {
    errorText.value = e instanceof Error ? e.message : String(e)
    return null
  }
}

function fitExtent(ext: EventExtent): void {
  fitBox(AMap, map, { west: ext.minLng, south: ext.minLat, east: ext.maxLng, north: ext.maxLat }, 48, 17)
}

async function showAll(): Promise<void> {
  const m = map
  if (!m) {
    return
  }
  errorText.value = ''
  const ext = await loadExtent()
  if (map !== m) {
    return
  }
  if (ext) {
    fitExtent(ext)
  } else if (!errorText.value) {
    ElMessage.info('目前没有生效或待确认的事件')
  }
}

function focusEvent(ev: MapEvent): void {
  selectedId.value = ev.id
  if (!map || !markers.has(ev.id)) {
    return
  }
  map.setCenter([ev.lng, ev.lat], true)
  openInfo(ev.id)
}

function byLastEvidence(a: MapEvent, b: MapEvent): number {
  return Date.parse(a.lastEvidenceAt) - Date.parse(b.lastEvidenceAt)
}

interface SavedView {
  lat: number
  lng: number
  zoom: number
}

function saveView(): void {
  if (!map) {
    return
  }
  const c = map.getCenter()
  localStorage.setItem(VIEW_KEY, JSON.stringify({ lat: c.getLat(), lng: c.getLng(), zoom: map.getZoom() }))
}

function readView(): SavedView | null {
  try {
    const v = JSON.parse(localStorage.getItem(VIEW_KEY) ?? 'null') as Partial<SavedView> | null
    if (v && Number.isFinite(v.lat) && Number.isFinite(v.lng) && Number.isFinite(v.zoom)) {
      return v as SavedView
    }
  } catch {
    // 缓存损坏就当没有
  }
  return null
}

function onViewChange(): void {
  saveView()
  scheduleLoad()
}

onMounted(async () => {
  const el = mapEl.value
  if (!el) {
    return
  }
  // 从事件详情、看板点“在地图上查看”过来：定位到事件并选中；否则回到上次的视野
  const focus = { lat: Number(route.query.lat), lng: Number(route.query.lng), event: Number(route.query.event) }
  const saved = readView()
  let center: [number, number] | undefined
  let zoom: number | undefined
  if (Number.isFinite(focus.lat) && Number.isFinite(focus.lng)) {
    center = [focus.lng, focus.lat]
    zoom = 18
    if (Number.isFinite(focus.event)) selectedId.value = focus.event
  } else if (saved) {
    center = [saved.lng, saved.lat]
    zoom = saved.zoom
  }
  let created: { AMap: AMapNamespace; map: AMapNamespace }
  try {
    created = await createMap(el, { center, zoom })
  } catch (e) {
    mapError.value = e instanceof Error ? e.message : String(e)
    return
  }
  if (disposed) {
    created.map.destroy()
    return
  }
  AMap = created.AMap
  const m = created.map
  map = m
  infoWindow = new AMap.InfoWindow({ offset: new AMap.Pixel(0, -MARKER_SIZE / 2), closeWhenClickMap: true })
  infoWindow.on('close', () => {
    if (selectedId.value === openId) {
      selectedId.value = null
    }
    openId = null
  })
  await whenReady(m)
  if (map !== m) {
    return
  }
  if (!center) {
    // 第一次打开：定位到现有事件；还没有事件就停在默认视野
    const ext = await loadExtent()
    if (map !== m) {
      return
    }
    if (ext) fitExtent(ext)
  }
  m.on('moveend', onViewChange)
  m.on('zoomend', onViewChange)
  renderMarkers()
  scheduleLoad()
  restartAutoRefresh()
})

onBeforeUnmount(() => {
  disposed = true
  window.clearTimeout(debounceTimer)
  window.clearInterval(refreshTimer)
  controller?.abort()
  infoWindow?.close()
  map?.destroy()
  map = null
  infoWindow = null
  markers.clear()
  markerEls.clear()
  iconKeys.clear()
  byId.clear()
})
</script>

<template>
  <section class="event-map">
    <div class="toolbar">
      <div class="filter">
        <span class="filter-label" aria-hidden="true">状态</span>
        <!-- Element Plus 默认 aria-label 是 checkbox-group，读屏会念出来，这里换成筛选项名称 -->
        <el-checkbox-group v-model="statusFilter" aria-label="状态">
          <el-checkbox value="ACTIVE">生效</el-checkbox>
          <el-checkbox value="PENDING">待确认</el-checkbox>
        </el-checkbox-group>
      </div>
      <div class="filter">
        <span class="filter-label" aria-hidden="true">严重度</span>
        <!-- Element Plus 默认 aria-label 是 checkbox-group，读屏会念出来，这里换成筛选项名称 -->
        <el-checkbox-group v-model="severityFilter" aria-label="严重度">
          <el-checkbox v-for="s in SEVERITIES" :key="s" :value="s">{{ s }} 级</el-checkbox>
        </el-checkbox-group>
      </div>
      <div class="filter">
        <span class="filter-label" aria-hidden="true">大类</span>
        <!-- Element Plus 默认 aria-label 是 checkbox-group，读屏会念出来，这里换成筛选项名称 -->
        <el-checkbox-group v-model="categoryFilter" aria-label="大类">
          <el-checkbox v-for="code in CATEGORIES" :key="code" :value="code">
            {{ code }} {{ CATEGORY_LABEL[code] }}
          </el-checkbox>
        </el-checkbox-group>
      </div>
      <div class="actions">
        <el-switch v-model="autoRefresh" :active-text="`每 ${refreshMs / 1000} 秒刷新`" />
        <el-button :loading="loading" @click="load">刷新</el-button>
        <el-button @click="showAll">查看全部事件</el-button>
      </div>
    </div>

    <div class="body">
      <div class="map-col">
        <div class="map-wrap">
          <div ref="mapEl" class="map" role="region" aria-label="障碍事件地图，右侧列表是同样的内容" />
          <p v-if="mapError" class="map-hint error" role="alert">{{ mapError }}</p>
          <p v-else-if="tooWide" class="map-hint" role="status">范围太大（经纬度跨度超过 1 度），请放大地图后查看</p>
        </div>
        <!-- 图例放在地图下面：叠在地图上会挡住高德的标志、比例尺和信息窗口 -->
        <details class="legend" open>
          <summary>图例</summary>
          <div class="legend-group">
            <span class="legend-title">形状：大类</span>
            <span v-for="item in legendShapes" :key="item.key" class="legend-item">
              <span class="legend-icon" v-html="item.svg" />{{ item.text }}
            </span>
          </div>
          <div class="legend-group">
            <span class="legend-title">颜色：严重度</span>
            <span v-for="item in legendSeverity" :key="item.key" class="legend-item">
              <span class="legend-icon" v-html="item.svg" />{{ item.text }}
            </span>
          </div>
          <div class="legend-group">
            <span class="legend-title">样式：状态</span>
            <span v-for="item in legendStatus" :key="item.key" class="legend-item">
              <span class="legend-icon" v-html="item.svg" />{{ item.text }}
            </span>
          </div>
        </details>
      </div>

      <aside class="panel" aria-label="可视范围内的事件列表">
        <p class="summary" role="status" aria-live="polite">
          {{ summary }}<span v-if="lastLoadedAt && !tooWide"> · 更新于 {{ lastLoadedAt }}</span>
        </p>
        <el-alert v-if="errorText" :title="errorText" type="error" show-icon :closable="false" />
        <el-alert
          v-if="events.length >= MAX_ROWS"
          title="可视范围内超过 1000 个事件，只显示最近的 1000 个，请放大地图"
          type="warning"
          show-icon
          :closable="false"
        />
        <div class="table-wrap">
          <el-table
            :data="filtered"
            height="100%"
            row-key="id"
            highlight-current-row
            :current-row-key="selectedId ?? undefined"
            :default-sort="{ prop: 'lastEvidenceAt', order: 'descending' }"
            empty-text="可视范围内没有符合条件的事件"
            @row-click="focusEvent"
          >
            <el-table-column label="类型（点击在地图上定位）" min-width="160">
              <template #default="{ row }">
                <!-- 用按钮而不只靠行点击：键盘和读屏用户也能定位 -->
                <button type="button" class="type-cell" @click.stop="focusEvent(row)">
                  <span class="row-icon" v-html="rowIcon(row)" /><span>{{ row.typeCode }} {{ row.typeName }}</span>
                </button>
              </template>
            </el-table-column>
            <el-table-column prop="severity" label="严重度" width="76" sortable />
            <el-table-column label="状态" width="68">
              <template #default="{ row }">{{ STATUS_LABEL[row.status] ?? row.status }}</template>
            </el-table-column>
            <el-table-column prop="credibility" label="可信度" width="76" sortable>
              <template #default="{ row }">{{ formatPercent(row.credibility) }}</template>
            </el-table-column>
            <el-table-column prop="lastEvidenceAt" label="最近证据" width="104" sortable :sort-method="byLastEvidence">
              <template #default="{ row }">{{ formatTime(row.lastEvidenceAt) }}</template>
            </el-table-column>
          </el-table>
        </div>
      </aside>
    </div>
  </section>
</template>

<style scoped>
.event-map {
  height: 100%;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 24px;
  padding: 8px 16px;
  background: #fff;
  border: 1px solid var(--iw-border);
  border-radius: 6px;
}

.filter {
  display: flex;
  align-items: center;
  gap: 8px;
}

.filter-label {
  flex-shrink: 0;
  white-space: nowrap;
  font-size: 14px;
  color: var(--iw-muted);
}

.actions {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 8px;
}

.body {
  flex: 1;
  min-height: 0;
  display: flex;
  gap: 12px;
}

.map-col {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.map-wrap {
  position: relative;
  flex: 1;
  min-height: 0;
  border: 1px solid var(--iw-border);
  border-radius: 6px;
  overflow: hidden;
}

/* 地图自成一个层叠上下文，提示浮在整张地图上面 */
.map {
  position: absolute;
  inset: 0;
  z-index: 0;
}

.map-hint {
  position: absolute;
  z-index: 1;
  top: 12px;
  left: 50%;
  transform: translateX(-50%);
  margin: 0;
  padding: 6px 12px;
  background: rgba(31, 35, 41, 0.88);
  color: #fff;
  border-radius: 4px;
  font-size: 13px;
}

.map-hint.error {
  background: #b42318;
}

.legend {
  box-sizing: border-box;
  padding: 6px 10px;
  background: #fff;
  border: 1px solid var(--iw-border);
  border-radius: 6px;
  font-size: 12px;
}

.legend summary {
  cursor: pointer;
  color: var(--iw-muted);
}

.legend[open] summary {
  margin-bottom: 4px;
}

.legend-group {
  margin-top: 2px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px 10px;
}

.legend-title {
  min-width: 76px;
  color: var(--iw-muted);
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 3px;
}

.legend-icon :deep(svg) {
  display: block;
  width: 16px;
  height: 16px;
}

.panel {
  width: 520px;
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px;
  background: #fff;
  border: 1px solid var(--iw-border);
  border-radius: 6px;
}

.summary {
  margin: 0;
  font-size: 13px;
  color: var(--iw-muted);
}

.table-wrap {
  flex: 1;
  min-height: 0;
}

.type-cell {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 0;
  border: none;
  background: none;
  font: inherit;
  color: var(--el-color-primary);
  text-align: left;
  cursor: pointer;
}

.type-cell:hover span:last-child {
  text-decoration: underline;
}

.type-cell:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
}

.row-icon :deep(svg) {
  display: block;
  width: 18px;
  height: 18px;
}

/* 窄屏：地图在上、列表在下，整页滚动（宽屏时地图和列表并排、铺满一屏） */
@media (max-width: 1200px) {
  .event-map {
    height: auto;
  }

  .body {
    flex: none;
    flex-direction: column;
  }

  .map-col {
    flex: none;
  }

  .map-wrap {
    flex: none;
    height: 460px;
  }

  .panel {
    width: auto;
    height: 420px;
  }
}
</style>
