<script setup lang="ts">
import { ElMessage } from 'element-plus'
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, shallowRef } from 'vue'
import { ApiError } from '../api/http'
import { decideReviewTask, fetchObstacleTypes, fetchOriginalPhoto, fetchReviewQueue, fetchReviewTask } from '../api/review'
import type { DecisionRequest, DecisionResult, ObstacleType, ReviewTaskDetail, ReviewTaskSummary } from '../api/types'
import { AMAP_CRS, boxOf, createMap, fitBox, whenReady, type AMapNamespace } from '../map/amap'
import { markerSvg, severityColor } from '../map/markers'
import { formatPercent, formatTime } from '../utils/format'
import {
  CATEGORY_LABEL,
  REVIEW_REASON_COLOR,
  REVIEW_REASON_LABEL,
  REVIEW_TARGET_LABEL,
  STATUS_LABEL,
  severityText,
} from '../utils/labels'

/*
 * 复核工作台（FR-W03，规划 §7.3）：左栏队列按优先级排序；中栏照片（默认打码版，按住 V 看原图并记审计）和小地图；
 * 右栏 AI 结论、上报者信誉、候选事件、相似图片和复核操作。全键盘操作，目标每条 15 秒以内（处理后提示用时）。
 */
/** 小地图是高德底图（GCJ-02），任务详情按 GCJ-02 取坐标（铁律 1） */
const CRS = AMAP_CRS
const SEVERITIES = [1, 2, 3, 4, 5]
/** 已被别人处理过（后端 IDEMPOTENCY_CONFLICT）。 */
const CODE_ALREADY_DONE = 'A0506'

const queue = ref<ReviewTaskSummary[]>([])
const queueTotal = ref(0)
const loadingQueue = ref(false)
const selectedId = ref<number | null>(null)
const detail = shallowRef<ReviewTaskDetail | null>(null)
const loadingDetail = ref(false)
const deciding = ref(false)
const types = ref<ObstacleType[]>([])
const form = reactive<{ typeCode: string; severity: number; mergeInto: number | null }>({
  typeCode: '',
  severity: 3,
  mergeInto: null,
})
const originalUrl = ref<string | null>(null)
const showOriginal = ref(false)
const loadingOriginal = ref(false)
const lastResult = ref('')
const typeSelect = ref<{ focus: () => void; blur: () => void } | null>(null)
const mapEl = ref<HTMLDivElement | null>(null)

let openedAt = 0
let originalHeld = false
let AMap: AMapNamespace = null
let miniMap: AMapNamespace = null
let miniOverlays: AMapNamespace[] = []
/** 切换任务很快时，只画最后一次 */
let miniMapSeq = 0
const miniMapError = ref('')

const typeGroups = computed(() =>
  Object.keys(CATEGORY_LABEL)
    .map((c) => ({ code: c, label: `${c} ${CATEGORY_LABEL[c]}`, options: types.value.filter((t) => t.category === c) }))
    .filter((g) => g.options.length > 0),
)
const ai = computed(() => detail.value?.report.ai ?? null)
const canMerge = computed(() => detail.value?.targetType === 'REPORT' && detail.value.candidates.length > 0)
const otherUserSimilar = computed(() => detail.value?.similarPhotos.filter((p) => !p.sameUser) ?? [])
const photoUrl = computed(() =>
  showOriginal.value && originalUrl.value ? originalUrl.value : (detail.value?.report.redactedPhotoUrl ?? null),
)

function typeName(code: string | null | undefined): string {
  return code ? (types.value.find((t) => t.code === code)?.name ?? '') : ''
}

function waitingText(minutes: number): string {
  if (minutes < 60) return `${minutes} 分钟`
  if (minutes < 24 * 60) return `${(minutes / 60).toFixed(1)} 小时`
  return `${Math.floor(minutes / (24 * 60))} 天`
}

function message(e: unknown): string {
  return e instanceof Error ? e.message : String(e)
}

async function loadTypes(): Promise<void> {
  try {
    types.value = await fetchObstacleTypes()
  } catch (e) {
    ElMessage.error(message(e))
  }
}

async function loadQueue(): Promise<void> {
  loadingQueue.value = true
  try {
    const page = await fetchReviewQueue(1, 100)
    queue.value = page.records
    queueTotal.value = page.total
    if (!queue.value.some((t) => t.id === selectedId.value)) {
      await select(queue.value[0]?.id ?? null)
    }
  } catch (e) {
    ElMessage.error(message(e))
  } finally {
    loadingQueue.value = false
  }
}

async function select(id: number | null): Promise<void> {
  selectedId.value = id
  detail.value = null
  originalUrl.value = null
  showOriginal.value = false
  if (id === null) {
    return
  }
  loadingDetail.value = true
  try {
    const d = await fetchReviewTask(id, CRS)
    if (selectedId.value !== id) {
      return
    }
    detail.value = d
    form.typeCode = d.event?.typeCode ?? d.report.userTypeCode ?? d.report.ai?.typeCode ?? ''
    form.severity = d.event?.severity ?? d.report.userSeverity ?? d.report.ai?.severity ?? 3
    form.mergeInto = d.candidates[0]?.id ?? null
    openedAt = Date.now()
    await nextTick()
    void renderMiniMap(d)
  } catch (e) {
    ElMessage.error(message(e))
  } finally {
    if (selectedId.value === id) {
      loadingDetail.value = false
    }
  }
}

function move(step: number): void {
  if (queue.value.length === 0) return
  const i = queue.value.findIndex((t) => t.id === selectedId.value)
  const next = queue.value[Math.min(Math.max(i + step, 0), queue.value.length - 1)]
  if (next && next.id !== selectedId.value) {
    void select(next.id)
  }
}

async function decide(decision: DecisionRequest['decision']): Promise<void> {
  const d = detail.value
  if (!d || deciding.value) return
  const body: DecisionRequest = { decision }
  if (decision !== 'REJECT') {
    if (!form.typeCode) {
      ElMessage.warning('先选择障碍类型（按 T）')
      return
    }
    body.typeCode = form.typeCode
    body.severity = form.severity
  }
  if (decision === 'MERGE') {
    if (d.targetType !== 'REPORT') {
      ElMessage.warning('已融合的事件暂不支持合并，请通过或驳回')
      return
    }
    if (form.mergeInto === null) {
      ElMessage.warning('附近没有可以合并的事件')
      return
    }
    body.mergeIntoEventId = form.mergeInto
  }
  deciding.value = true
  try {
    const result = await decideReviewTask(d.id, body)
    const seconds = ((Date.now() - openedAt) / 1000).toFixed(1)
    lastResult.value = `${resultText(result)}，用时 ${seconds} 秒`
    ElMessage.success(lastResult.value)
    removeAndAdvance(d.id)
  } catch (e) {
    ElMessage.error(message(e))
    if (e instanceof ApiError && e.code === CODE_ALREADY_DONE) {
      removeAndAdvance(d.id)
    }
  } finally {
    deciding.value = false
  }
}

function resultText(r: DecisionResult): string {
  const head = { APPROVE: '已通过', REJECT: '已驳回', MERGE: '已合并' }[r.decision]
  const event =
    r.eventId == null
      ? ''
      : `事件 #${r.eventId} ${STATUS_LABEL[r.eventStatus ?? ''] ?? r.eventStatus ?? ''}` +
        (r.credibility == null ? '' : `（可信度 ${formatPercent(r.credibility)}）`)
  return [head, event, r.note ?? '', `上报者信誉 ${r.reporterReliability.toFixed(2)}`].filter(Boolean).join('，')
}

function removeAndAdvance(id: number): void {
  const i = queue.value.findIndex((t) => t.id === id)
  if (i >= 0) {
    queue.value.splice(i, 1)
    queueTotal.value = Math.max(0, queueTotal.value - 1)
  }
  const next = queue.value[Math.min(Math.max(i, 0), queue.value.length - 1)]
  void select(next?.id ?? null)
}

/** 按住看原图：第一次按下时向后端申请临时链接（记审计），松开就切回打码版。 */
async function holdStart(): Promise<void> {
  const d = detail.value
  if (!d) return
  originalHeld = true
  if (!originalUrl.value) {
    if (loadingOriginal.value) return
    loadingOriginal.value = true
    try {
      originalUrl.value = (await fetchOriginalPhoto(d.id)).url
    } catch (e) {
      ElMessage.error(message(e))
      return
    } finally {
      loadingOriginal.value = false
    }
  }
  showOriginal.value = originalHeld && detail.value?.id === d.id
}

function holdEnd(): void {
  originalHeld = false
  showOriginal.value = false
}

function isTyping(target: EventTarget | null): boolean {
  const el = target as HTMLElement | null
  if (!el) return false
  if (el.isContentEditable || el.tagName === 'TEXTAREA' || el.tagName === 'SELECT') return true
  return el.tagName === 'INPUT' && !['radio', 'checkbox', 'button', 'submit'].includes((el as HTMLInputElement).type)
}

function onKeydown(e: KeyboardEvent): void {
  if (e.ctrlKey || e.metaKey || e.altKey || isTyping(e.target)) return
  const key = e.key.toLowerCase()
  if (key === 'v') {
    e.preventDefault()
    if (!e.repeat) void holdStart()
    return
  }
  if (e.repeat) return
  if (/^[1-5]$/.test(key)) {
    form.severity = Number(key)
    e.preventDefault()
    return
  }
  const actions: Record<string, () => void> = {
    a: () => void decide('APPROVE'),
    r: () => void decide('REJECT'),
    m: () => void decide('MERGE'),
    t: () => typeSelect.value?.focus(),
    arrowleft: () => move(-1),
    arrowright: () => move(1),
  }
  const action = actions[key]
  if (action) {
    e.preventDefault()
    action()
  }
}

function onKeyup(e: KeyboardEvent): void {
  if (e.key.toLowerCase() === 'v') holdEnd()
}

/** 小地图上的圆点（上报位置、候选事件）；悬停提示用 title，属性赋值不经过 HTML 解析。 */
function dot(fill: string, size: number, borderWidth: number, title: string): HTMLElement {
  const el = document.createElement('div')
  el.title = title
  el.style.cssText =
    `width:${size}px;height:${size}px;box-sizing:border-box;border-radius:50%;` +
    `background:${fill};border:${borderWidth}px solid #1f2329`
  return el
}

async function renderMiniMap(d: ReviewTaskDetail): Promise<void> {
  const seq = ++miniMapSeq
  const el = mapEl.value
  if (!el) return
  const report: [number, number] = [d.report.lng, d.report.lat]
  if (!miniMap || miniMap.getContainer() !== el) {
    miniMap?.destroy()
    miniMap = null
    try {
      // keyboard: false —— 小地图只做预览；否则点过地图后 ← → 会被地图拿去平移，切换任务的快捷键就失效了
      const created = await createMap(el, { center: report, zoom: 18, keyboard: false })
      if (seq !== miniMapSeq || mapEl.value !== el) {
        created.map.destroy()
        return
      }
      AMap = created.AMap
      miniMap = created.map
      miniOverlays = []
      miniMapError.value = ''
      await whenReady(miniMap)
    } catch (e) {
      miniMapError.value = e instanceof Error ? e.message : String(e)
      return
    }
    if (seq !== miniMapSeq) return
  }
  const m = miniMap
  m.remove(miniOverlays)
  miniOverlays = []
  const points: number[][] = [report]
  if (d.report.accuracyM) {
    miniOverlays.push(new AMap.Circle({
      center: report, radius: d.report.accuracyM, strokeColor: '#1f6feb', strokeWeight: 1,
      fillColor: '#1f6feb', fillOpacity: 0.08, bubble: true,
    }))
  }
  const reportLabel = d.report.locSource === 'MANUAL' ? '上报位置（上报者在地图上校正过）' : '上报位置'
  miniOverlays.push(new AMap.Marker({ position: report, content: dot('#1f6feb', 14, 2, reportLabel), anchor: 'center', zIndex: 120 }))
  if (d.event) {
    const p: [number, number] = [d.event.lng, d.event.lat]
    points.push(p)
    const icon = document.createElement('div')
    icon.className = 'iw-marker'
    icon.title = `复核的事件 #${d.event.id}`
    icon.innerHTML = markerSvg({ category: d.event.category, severity: d.event.severity, pending: d.event.status === 'PENDING' })
    miniOverlays.push(new AMap.Marker({ position: p, content: icon, anchor: 'center', zIndex: 130 }))
  }
  for (const c of d.candidates) {
    const p: [number, number] = [c.lng, c.lat]
    points.push(p)
    const title = `候选 #${c.id} ${c.typeCode} ${c.typeName}（${Math.round(c.distanceM)} 米）`
    miniOverlays.push(new AMap.Marker({ position: p, content: dot('#ffffff', 12, 1.5, title), anchor: 'center', zIndex: 110 }))
  }
  m.add(miniOverlays)
  if (points.length === 1) {
    m.setZoomAndCenter(18, report, true)
  } else {
    fitBox(AMap, m, boxOf(points, 0.4), 16, 18)
  }
}

onMounted(() => {
  window.addEventListener('keydown', onKeydown)
  window.addEventListener('keyup', onKeyup)
  void loadTypes()
  void loadQueue()
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
  window.removeEventListener('keyup', onKeyup)
  miniMapSeq++
  miniMap?.destroy()
  miniMap = null
})
</script>

<template>
  <section class="workbench">
    <aside class="queue" aria-label="待复核队列">
      <header class="queue-head">
        <span>待复核 {{ queueTotal }} 条</span>
        <el-button size="small" :loading="loadingQueue" @click="loadQueue">刷新</el-button>
      </header>
      <p v-if="!loadingQueue && queue.length === 0" class="empty">队列已经清空，辛苦了。</p>
      <ul class="queue-list">
        <li v-for="t in queue" :key="t.id">
          <button
            type="button"
            class="queue-item"
            :class="{ active: t.id === selectedId }"
            :aria-current="t.id === selectedId ? 'true' : undefined"
            :style="{ borderLeftColor: severityColor(t.severity) }"
            @click="select(t.id)"
          >
            <span class="qi-title">L{{ t.severity }} · {{ t.typeCode }} {{ t.typeName }}</span>
            <span class="qi-tags">
              <span v-for="r in t.reasons" :key="r" class="iw-chip" :style="{ '--chip-color': REVIEW_REASON_COLOR[r] }">
                {{ REVIEW_REASON_LABEL[r] ?? r }}
              </span>
            </span>
            <span class="qi-meta">
              #{{ t.id }} · {{ REVIEW_TARGET_LABEL[t.targetType] ?? t.targetType }} · 等待 {{ waitingText(t.waitingMinutes) }}
              · 优先级 {{ t.priority.toFixed(1) }}
            </span>
          </button>
        </li>
      </ul>
    </aside>

    <div class="center">
      <div v-if="!detail" class="placeholder">{{ loadingDetail ? '加载中……' : '在左侧选择一条复核任务' }}</div>
      <template v-else>
        <div class="photo-box">
          <img v-if="photoUrl" :src="photoUrl" :alt="showOriginal ? '上报原图' : '上报照片（打码版）'" class="photo" />
          <p v-else class="no-photo">
            这张照片没有打码版（AI 服务没有处理到）。<br />按住 V 或下面的按钮查看原图，会记审计。
          </p>
          <span v-if="photoUrl" class="photo-badge">{{ showOriginal ? '原图（已记审计）' : '打码版' }}</span>
        </div>
        <div class="photo-actions">
          <el-button
            size="small"
            :loading="loadingOriginal"
            @mousedown="holdStart"
            @mouseup="holdEnd"
            @mouseleave="holdEnd"
            @touchstart.prevent="holdStart"
            @touchend="holdEnd"
          >
            按住查看原图（V）
          </el-button>
          <span class="muted small">每条任务第一次查看原图时记一条审计</span>
        </div>
        <div ref="mapEl" class="mini-map" role="region" aria-label="小地图：上报位置、精度圈、复核的事件和附近候选事件" />
        <p v-if="miniMapError" class="muted small" role="alert">{{ miniMapError }}</p>
      </template>
    </div>

    <aside class="side" aria-label="复核信息与操作">
      <template v-if="detail">
        <section class="card">
          <h2>AI 结论</h2>
          <p v-if="!ai" class="muted">AI 还没有结果</p>
          <p v-else-if="ai.failed" class="warn">AI 识别失败，请人工判断类型</p>
          <template v-else>
            <p class="ai-type">{{ ai.typeCode }} {{ typeName(ai.typeCode) }}</p>
            <p>
              严重度 {{ ai.severity != null ? severityText(ai.severity) : '—' }} · 有障碍的概率
              {{ formatPercent(ai.obstacleProb ?? 0) }}
            </p>
            <p v-if="ai.description" class="muted">{{ ai.description }}</p>
            <p v-if="ai.obstaclePresent === false" class="warn">AI 认为照片里可能没有障碍</p>
            <p class="muted small">来源 {{ ai.provider ?? '—' }} · {{ ai.model ?? '—' }}</p>
          </template>
          <p>
            上报者选择：{{ detail.report.userTypeCode ?? '—' }} {{ detail.report.userTypeName ?? '' }}
            <template v-if="detail.report.userSeverity != null"> · {{ severityText(detail.report.userSeverity) }}</template>
          </p>
          <p class="reasons">
            <span v-for="r in detail.reasons" :key="r" class="iw-chip" :style="{ '--chip-color': REVIEW_REASON_COLOR[r] }">
              {{ REVIEW_REASON_LABEL[r] ?? r }}
            </span>
          </p>
        </section>

        <section class="card">
          <h2>上报者</h2>
          <p>{{ detail.reporter.displayName }} · 信誉 {{ detail.reporter.reliability.toFixed(2) }}</p>
          <p class="muted">
            累计上报 {{ detail.reporter.reportCount }} 次，复核证实 {{ detail.reporter.approvedCount }} 次、驳回
            {{ detail.reporter.rejectedCount }} 次
          </p>
          <p class="muted small">
            上报于 {{ formatTime(detail.report.createdAt) }}（北京时间）
            <!-- 校正过的精度是固定的 5 米，不是手机给的，不显示成“定位精度”（FR-U03） -->
            <template v-if="detail.report.locSource === 'MANUAL'"> · 位置经上报者在地图上校正，不是手机定位</template>
            <template v-else-if="detail.report.accuracyM != null"> · 定位精度 ±{{ Math.round(detail.report.accuracyM) }} 米</template>
          </p>
        </section>

        <section v-if="detail.event" class="card">
          <h2>
            复核的事件
            <router-link :to="{ name: 'event-detail', params: { id: detail.event.id } }">#{{ detail.event.id }}</router-link>
          </h2>
          <p>
            {{ detail.event.typeCode }} {{ detail.event.typeName }} ·
            {{ STATUS_LABEL[detail.event.status] ?? detail.event.status }} · 可信度
            {{ formatPercent(detail.event.credibility) }}
          </p>
          <p class="muted">
            独立上报 {{ detail.event.reporterCount }} 人 · 首次发现 {{ formatTime(detail.event.firstSeenAt) }}
          </p>
        </section>

        <section class="card">
          <h2>附近候选事件（50 米内）</h2>
          <p v-if="detail.candidates.length === 0" class="muted">没有</p>
          <el-radio-group v-else v-model="form.mergeInto" class="candidates" :disabled="detail.targetType !== 'REPORT'">
            <el-radio v-for="c in detail.candidates" :key="c.id" :value="c.id">
              #{{ c.id }} {{ c.typeCode }} {{ c.typeName }} · {{ STATUS_LABEL[c.status] ?? c.status }} ·
              {{ formatPercent(c.credibility) }} · {{ Math.round(c.distanceM) }} 米
            </el-radio>
          </el-radio-group>
          <p v-if="detail.targetType !== 'REPORT' && detail.candidates.length" class="muted small">
            已融合的事件暂不支持合并
          </p>
        </section>

        <section v-if="detail.similarPhotos.length" class="card">
          <h2>相似图片</h2>
          <p v-if="otherUserSimilar.length" class="warn">
            有 {{ otherUserSimilar.length }} 张其他用户的高度相似图片，可能是盗图
          </p>
          <ul class="similar">
            <li v-for="s in detail.similarPhotos" :key="s.reportId">
              上报 #{{ s.reportId }} · {{ s.sameUser ? '同一用户' : '其他用户' }} · 汉明距离 {{ s.hammingDistance }}
            </li>
          </ul>
        </section>

        <section class="card decision" aria-label="复核操作">
          <h2>复核结论</h2>
          <el-form label-position="top" @submit.prevent>
            <el-form-item label="类型（T）">
              <!-- T 聚焦后直接输入编码或名称筛选，回车选中第一个匹配项，选完自动离开输入框，快捷键继续可用 -->
              <el-select
                ref="typeSelect"
                v-model="form.typeCode"
                filterable
                default-first-option
                automatic-dropdown
                placeholder="选择类型"
                @change="typeSelect?.blur()"
              >
                <el-option-group v-for="g in typeGroups" :key="g.code" :label="g.label">
                  <el-option v-for="t in g.options" :key="t.code" :value="t.code" :label="`${t.code} ${t.name}`" />
                </el-option-group>
              </el-select>
            </el-form-item>
            <el-form-item label="严重度（数字键 1–5）">
              <el-radio-group v-model="form.severity" size="small">
                <el-radio-button v-for="s in SEVERITIES" :key="s" :value="s">{{ s }}</el-radio-button>
              </el-radio-group>
            </el-form-item>
          </el-form>
          <div class="buttons">
            <el-button type="success" :loading="deciding" @click="decide('APPROVE')">通过（A）</el-button>
            <el-button type="danger" :loading="deciding" @click="decide('REJECT')">驳回（R）</el-button>
            <el-button :disabled="!canMerge" :loading="deciding" @click="decide('MERGE')">合并（M）</el-button>
          </div>
          <p class="muted small">← → 切换上一条、下一条；按住 V 看原图</p>
        </section>
      </template>
      <p class="sr-only" role="status" aria-live="polite">{{ lastResult }}</p>
    </aside>
  </section>
</template>

<style scoped>
.workbench {
  height: 100%;
  display: grid;
  grid-template-columns: 300px minmax(0, 1fr) 380px;
  gap: 12px;
}

.queue,
.side {
  display: flex;
  flex-direction: column;
  min-height: 0;
  overflow-y: auto;
  background: #fff;
  border: 1px solid var(--iw-border);
  border-radius: 6px;
}

.queue-head {
  position: sticky;
  top: 0;
  z-index: 1;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 12px;
  background: #fff;
  border-bottom: 1px solid var(--iw-border);
  font-size: 14px;
}

.queue-list {
  margin: 0;
  padding: 0;
  list-style: none;
}

.queue-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
  width: 100%;
  padding: 10px 12px;
  border: none;
  border-left: 4px solid transparent;
  border-bottom: 1px solid var(--iw-border);
  background: #fff;
  font: inherit;
  text-align: left;
  cursor: pointer;
}

.queue-item:hover {
  background: #f5f7fa;
}

.queue-item.active {
  background: var(--el-color-primary-light-9);
}

.queue-item:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: -2px;
}

.qi-title {
  font-size: 14px;
  font-weight: 600;
}

.qi-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.qi-meta {
  font-size: 12px;
  color: var(--iw-muted);
}

.empty,
.placeholder {
  margin: 24px;
  color: var(--iw-muted);
}

.center {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;
  min-height: 0;
}

.photo-box {
  position: relative;
  flex: 1;
  min-height: 240px;
  display: flex;
  align-items: center;
  justify-content: center;
  background: #1f2329;
  border-radius: 6px;
  overflow: hidden;
}

.photo {
  max-width: 100%;
  max-height: 100%;
  object-fit: contain;
}

.no-photo {
  margin: 24px;
  color: #e5e7eb;
  text-align: center;
  line-height: 1.8;
}

.photo-badge {
  position: absolute;
  top: 8px;
  left: 8px;
  padding: 2px 8px;
  border-radius: 4px;
  background: rgba(255, 255, 255, 0.9);
  font-size: 12px;
}

.photo-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.mini-map {
  height: 220px;
  border: 1px solid var(--iw-border);
  border-radius: 6px;
}

.card {
  padding: 12px 14px;
  border-bottom: 1px solid var(--iw-border);
}

.card h2 {
  margin: 0 0 6px;
  font-size: 14px;
}

.card p {
  margin: 4px 0;
  font-size: 14px;
  line-height: 1.6;
}

.ai-type {
  font-size: 16px !important;
  font-weight: 600;
}

.reasons {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.candidates {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
}

.similar {
  margin: 4px 0 0;
  padding-left: 18px;
  font-size: 13px;
}

.decision .buttons {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.decision .el-select {
  width: 100%;
}

.muted {
  color: var(--iw-muted);
}

.small {
  font-size: 12px !important;
}

.warn {
  color: #a35a00;
}

@media (max-width: 1280px) {
  .workbench {
    grid-template-columns: 240px minmax(0, 1fr) 320px;
  }
}
</style>
