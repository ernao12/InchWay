<script setup lang="ts">
import L from 'leaflet'
import { ElMessage } from 'element-plus'
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useDemoClockStore } from '../stores/demoClock'
import { fetchEventExtent, fetchEventsInViewport, type Bbox } from '../api/admin'
import { ApiError, CODE_CANCELED } from '../api/http'
import type { Crs, EventExtent, MapEvent } from '../api/types'
import { eventIcon, markerSvg } from '../map/markers'
import { escapeHtml, formatClock, formatPercent, formatTime } from '../utils/format'
import { CATEGORY_LABEL, STATUS_LABEL, severityText } from '../utils/labels'

/*
 * 障碍事件地图（FR-W02）：点位按严重度、状态、大类筛选，点击看详情；右侧列表与地图内容相同，方便键盘和读屏用户。
 * 底图：高德 Key 申请下来之前先用 OpenStreetMap 瓦片。OSM 瓦片是 WGS-84，所以请求声明 crs=WGS84（铁律 1）；
 * 换高德底图后改成 GCJ02，坐标转换由后端在 API 边界完成，前端不做换算。
 */
const CRS: Crs = 'WGS84'
const TILE_URL = 'https://tile.openstreetmap.org/{z}/{x}/{y}.png'
const TILE_ATTRIBUTION =
  '&copy; <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener">OpenStreetMap</a> contributors'
/** 与后端一致：可视范围的经纬度跨度都不能超过 1 度，最多返回 1000 条。 */
const MAX_SPAN_DEG = 1
const MAX_ROWS = 1000
/** 可信度随时间衰减，后端按请求时刻现算，所以定时刷新。 */
const REFRESH_MS = 30_000
/** 演示时钟加速时改为 3 秒刷新一次，衰减过程看得见（FR-W11）。 */
const FAST_REFRESH_MS = 3_000
const VIEW_KEY = 'inchway.admin.mapView'
/** 没有活事件、也没有上次的视野时的默认视野：北京市中心（公开示例点，与试点无关）。 */
const FALLBACK_VIEW = { lat: 39.915, lng: 116.404, zoom: 13 }

const SEVERITIES = [1, 2, 3, 4, 5]

const route = useRoute()
const router = useRouter()
const demo = useDemoClockStore()
const refreshMs = computed(() => (demo.accelerated ? FAST_REFRESH_MS : REFRESH_MS))
const CATEGORIES = Object.keys(CATEGORY_LABEL)

const mapEl = ref<HTMLDivElement | null>(null)
let map: L.Map | null = null
const layer = L.layerGroup()
const markers = new Map<number, L.Marker>()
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

/** 按筛选结果增量更新图层：保留已有的点（弹窗不会因定时刷新而关闭），只在样式变化时换图标。 */
function renderMarkers(): void {
  const list = filtered.value
  const keep = new Set(list.map((e) => e.id))
  for (const [id, marker] of markers) {
    if (!keep.has(id)) {
      layer.removeLayer(marker)
      markers.delete(id)
      iconKeys.delete(id)
    }
  }
  byId.clear()
  for (const ev of list) {
    byId.set(ev.id, ev)
    const selected = ev.id === selectedId.value
    const key = [ev.typeCode, ev.category, ev.severity, ev.status, ev.recurrenceCount, selected].join('|')
    const existing = markers.get(ev.id)
    if (existing) {
      existing.setLatLng([ev.lat, ev.lng])
      if (iconKeys.get(ev.id) !== key) {
        existing.options.title = markerTitle(ev)
        existing.setIcon(eventIcon(ev, selected))
        iconKeys.set(ev.id, key)
      }
      existing.getPopup()?.update()
      continue
    }
    const marker = L.marker([ev.lat, ev.lng], {
      icon: eventIcon(ev, selected),
      title: markerTitle(ev),
      riseOnHover: true,
      keyboard: true,
    })
    const id = ev.id
    marker.bindPopup(
      () => {
        const current = byId.get(id)
        return current ? popupHtml(current) : ''
      },
      { maxWidth: 300 },
    )
    marker.on('click', () => {
      selectedId.value = id
    })
    marker.on('popupclose', () => {
      if (selectedId.value === id) {
        selectedId.value = null
      }
    })
    layer.addLayer(marker)
    markers.set(id, marker)
    iconKeys.set(id, key)
  }
}

watch([filtered, selectedId], renderMarkers)

let controller: AbortController | null = null
let debounceTimer: number | undefined
let refreshTimer: number | undefined

function currentBbox(m: L.Map): Bbox {
  const b = m.getBounds()
  return { west: b.getWest(), south: b.getSouth(), east: b.getEast(), north: b.getNorth() }
}

async function load(): Promise<void> {
  if (!map) {
    return
  }
  const bbox = currentBbox(map)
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

function fitExtent(m: L.Map, ext: EventExtent): void {
  m.fitBounds(
    [
      [ext.minLat, ext.minLng],
      [ext.maxLat, ext.maxLng],
    ],
    { padding: [48, 48], maxZoom: 17 },
  )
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
    fitExtent(m, ext)
  } else if (!errorText.value) {
    ElMessage.info('目前没有生效或待确认的事件')
  }
}

function focusEvent(ev: MapEvent): void {
  selectedId.value = ev.id
  const marker = markers.get(ev.id)
  if (!map || !marker) {
    return
  }
  map.panTo([ev.lat, ev.lng])
  marker.openPopup()
}

function byLastEvidence(a: MapEvent, b: MapEvent): number {
  return Date.parse(a.lastEvidenceAt) - Date.parse(b.lastEvidenceAt)
}

interface SavedView {
  lat: number
  lng: number
  zoom: number
}

function saveView(m: L.Map): void {
  const c = m.getCenter()
  localStorage.setItem(VIEW_KEY, JSON.stringify({ lat: c.lat, lng: c.lng, zoom: m.getZoom() }))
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

onMounted(async () => {
  if (!mapEl.value) {
    return
  }
  const m = L.map(mapEl.value, { zoomControl: true })
  L.tileLayer(TILE_URL, { maxZoom: 19, attribution: TILE_ATTRIBUTION }).addTo(m)
  layer.addTo(m)
  m.on('moveend', () => {
    saveView(m)
    scheduleLoad()
  })
  // 弹窗里的“查看可信度时间线”走前端路由（Leaflet 会拦住弹窗内的点击冒泡，所以在弹窗打开时单独绑定）
  m.on('popupopen', (e: L.PopupEvent) => {
    const link = e.popup.getElement()?.querySelector<HTMLAnchorElement>('a[data-event-id]')
    link?.addEventListener('click', (ev) => {
      ev.preventDefault()
      void router.push({ name: 'event-detail', params: { id: link.dataset.eventId ?? '' } })
    })
  })
  map = m
  // 从事件详情点“在地图上查看”过来：定位到事件并选中
  const focus = { lat: Number(route.query.lat), lng: Number(route.query.lng), event: Number(route.query.event) }
  const saved = readView()
  if (Number.isFinite(focus.lat) && Number.isFinite(focus.lng)) {
    m.setView([focus.lat, focus.lng], 18)
    if (Number.isFinite(focus.event)) selectedId.value = focus.event
  } else if (saved) {
    m.setView([saved.lat, saved.lng], saved.zoom)
  } else {
    // 第一次打开：定位到现有事件；还没有事件就用默认视野
    const ext = await loadExtent()
    if (map !== m) {
      return
    }
    if (ext) {
      fitExtent(m, ext)
    } else {
      m.setView([FALLBACK_VIEW.lat, FALLBACK_VIEW.lng], FALLBACK_VIEW.zoom)
    }
  }
  scheduleLoad()
  restartAutoRefresh()
})

onBeforeUnmount(() => {
  window.clearTimeout(debounceTimer)
  window.clearInterval(refreshTimer)
  controller?.abort()
  map?.remove()
  map = null
  markers.clear()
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
      <div class="map-wrap">
        <div ref="mapEl" class="map" role="region" aria-label="障碍事件地图，右侧列表是同样的内容" />
        <p v-if="tooWide" class="map-hint" role="status">范围太大（经纬度跨度超过 1 度），请放大地图后查看</p>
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

.map-wrap {
  position: relative;
  flex: 1;
  min-width: 0;
  border: 1px solid var(--iw-border);
  border-radius: 6px;
  overflow: hidden;
}

.map {
  position: absolute;
  inset: 0;
}

/* 高于事件点（600），低于弹窗（700） */
.map-hint,
.legend {
  position: absolute;
  z-index: 650;
}

.map-hint {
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

.legend {
  left: 10px;
  bottom: 10px;
  max-width: calc(100% - 20px);
  box-sizing: border-box;
  padding: 6px 10px;
  background: rgba(255, 255, 255, 0.95);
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
