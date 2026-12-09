<script setup lang="ts">
import { onLoad, onUnload } from '@dcloudio/uni-app'
import { computed, ref } from 'vue'
import { useToast } from 'wot-design-uni'
import { createDraft, getReport, listObstacleTypes, submitReport } from '../../api'
import { errorMessage } from '../../api/http'
import type { ObstacleType, ReportView, SubmitResult } from '../../api/types'
import RouteMap, { type MapPoint } from '../../components/RouteMap.vue'
import { formatPercent, newIdempotencyKey, sleep, toDateString } from '../../utils/format'
import { boxAround, distanceMeters, type Point } from '../../utils/geo'
import { EVENT_STATUS, distanceText, severityText } from '../../utils/labels'
import { requireLogin } from '../../utils/session'

/*
 * 随手拍（FR-U02，规划 §7.4）：拍照 → 定位 → 上传建草稿 → 轮询 AI 结论 → 用户确认或修正 → 提交融合。
 * 照片和定位都就绪后自动上传，少一步操作，也让“拍照后 8 秒内看到 AI 结论”（M2）更容易达到。
 * 定位统一取 WGS-84 并声明 crs=WGS84（铁律 1）：H5 浏览器给的就是 WGS-84，小程序也支持。
 * 确认这一步按 GCJ-02 取回草稿，在地图上画定位点和精度圈；定位偏了可以点地图校正（FR-U03），
 * 校正点按 GCJ-02 交给后端，由后端换算、核对离定位点不超过 200 米，来源记为 MANUAL。
 */
type Step = 'capture' | 'uploading' | 'recognizing' | 'confirm' | 'done'

interface Fix {
  lng: number
  lat: number
  accuracy?: number
}

/** 等 AI 结论的上限：Python 服务超时 12 秒、直连大模型 30 秒，再留些余量。 */
const POLL_TIMEOUT_MS = 45_000
const POLL_INTERVAL_MS = 1000
/** 预计结束日期最远 90 天（与后端的上限一致）。 */
const MAX_END_DAYS = 90
const DAY_MS = 24 * 3600 * 1000
const SEVERITIES = [1, 2, 3, 4, 5]
/** 核对位置的地图用 GCJ-02（两端的地图都是），坐标由后端按 crs 换算 */
const MAP_CRS = 'GCJ02'
/** 地图上校正位置最多挪多远（米），与后端一致 */
const MAX_CORRECTION_M = 200
/** 核对位置的地图至少框住定位点周围多远（米） */
const MAP_MIN_RADIUS_M = 40
/** 手动填坐标只在开发模式出现：电脑浏览器、模拟器没有定位时测试用，正式版本不显示。 */
const DEV = import.meta.env.DEV

const toast = useToast()
const step = ref<Step>('capture')
const photoPath = ref('')
const fix = ref<Fix | null>(null)
const locating = ref(false)
const locError = ref('')
const manualLng = ref('')
const manualLat = ref('')
const errorText = ref('')
const report = ref<ReportView | null>(null)
const aiSeconds = ref<number | null>(null)
const aiTimedOut = ref(false)
const types = ref<ObstacleType[]>([])
const typeCode = ref('')
const severity = ref(3)
const severityTouched = ref(false)
/** wd-datetime-picker 的值：选中后是当天 0 点的时间戳，没选是空字符串 */
const expectedEnd = ref<number | string>('')
const submitting = ref(false)
const result = ref<SubmitResult | null>(null)
/** 用户在地图上点的位置（GCJ-02）；没校正时为 null */
const corrected = ref<Point | null>(null)

let idempotencyKey = ''
let uploadStartedAt = 0
let disposed = false

const todayStart = (): number => {
  const d = new Date()
  d.setHours(0, 0, 0, 0)
  return d.getTime()
}
const minEndDate = todayStart()
const maxEndDate = minEndDate + MAX_END_DAYS * DAY_MS

const typeColumns = computed(() => types.value.map((t) => ({ value: t.code, label: `${t.code} ${t.name}` })))
const selectedType = computed(() => types.value.find((t) => t.code === typeCode.value) ?? null)
const ai = computed(() => report.value?.ai ?? null)
const aiTypeName = computed(() => {
  const code = ai.value?.typeCode
  if (!code) {
    return ''
  }
  const name = types.value.find((t) => t.code === code)?.name
  return name ? `${code} ${name}` : code
})

const manualFix = computed<Fix | null>(() => {
  if (!DEV || !manualLng.value.trim() || !manualLat.value.trim()) {
    return null
  }
  const lng = Number(manualLng.value)
  const lat = Number(manualLat.value)
  return Number.isFinite(lng) && Number.isFinite(lat) && Math.abs(lng) <= 180 && Math.abs(lat) <= 90
    ? { lng, lat }
    : null
})
const effectiveFix = computed(() => fix.value ?? manualFix.value)
const canUpload = computed(() => step.value === 'capture' && !!photoPath.value && !!effectiveFix.value)

/** 定位点（GCJ-02）：确认这一步按 GCJ-02 取回的草稿位置 */
const gnssPoint = computed<Point | null>(() => {
  const r = report.value
  return r && r.crs === MAP_CRS ? { lng: r.lng, lat: r.lat } : null
})
const movedMeters = computed(() => (corrected.value && gnssPoint.value ? distanceMeters(gnssPoint.value, corrected.value) : 0))
const locationPoints = computed<MapPoint[]>(() => {
  const p = corrected.value ?? gnssPoint.value
  return p ? [{ id: 1, lng: p.lng, lat: p.lat, kind: 'event', label: corrected.value ? '障碍位置（已校正）' : '障碍位置' }] : []
})
const accuracyCircle = computed(() => {
  const g = gnssPoint.value
  const accuracy = report.value?.accuracyM
  return g && accuracy ? { lng: g.lng, lat: g.lat, radius: accuracy } : null
})
const locationFocus = computed(() => {
  const g = gnssPoint.value
  return g ? boxAround(g, Math.max(report.value?.accuracyM ?? 0, MAP_MIN_RADIUS_M)) : null
})

const resultText = computed(() => {
  const f = result.value?.fusion
  if (!f) {
    return ''
  }
  return f.merged ? `已合并到附近的同类事件 #${f.eventId}` : `已新建事件 #${f.eventId}`
})

onLoad(() => {
  if (!requireLogin()) {
    return
  }
  void loadTypes()
  locate()
})

onUnload(() => {
  disposed = true
})

async function loadTypes(): Promise<void> {
  try {
    types.value = await listObstacleTypes()
  } catch (e) {
    toast.error(errorMessage(e, '障碍类型加载失败'))
  }
}

function locate(): void {
  locating.value = true
  locError.value = ''
  uni.getLocation({
    type: 'wgs84',
    isHighAccuracy: true,
    // 小程序：高精度定位最多等 8 秒；H5：浏览器定位的超时（不设默认 100 秒，权限弹窗没人点时会一直“正在定位”）
    highAccuracyExpireTime: 8000,
    success: (res) => {
      fix.value = { lng: res.longitude, lat: res.latitude, accuracy: res.accuracy }
    },
    fail: (err) => {
      locError.value = /auth|permission|denied/i.test(err.errMsg)
        ? '没有定位权限：请在设置里允许使用位置信息后重试'
        : '定位失败：请到开阔的地方重试'
    },
    complete: () => {
      locating.value = false
      if (canUpload.value) {
        void startUpload()
      }
    },
  })
}

function choosePhoto(): void {
  uni.chooseImage({
    count: 1,
    sizeType: ['compressed'],
    sourceType: ['camera', 'album'],
    success: (res) => {
      const paths = res.tempFilePaths
      photoPath.value = Array.isArray(paths) ? paths[0] : paths
      idempotencyKey = newIdempotencyKey()
      errorText.value = ''
      if (canUpload.value) {
        void startUpload()
      }
    },
  })
}

async function startUpload(): Promise<void> {
  const where = effectiveFix.value
  if (!canUpload.value || !where) {
    return
  }
  step.value = 'uploading'
  errorText.value = ''
  aiSeconds.value = null
  aiTimedOut.value = false
  uploadStartedAt = Date.now()
  try {
    const draft = await createDraft({
      filePath: photoPath.value,
      lng: where.lng,
      lat: where.lat,
      crs: 'WGS84',
      accuracy: where.accuracy,
      idempotencyKey,
    })
    report.value = draft
    step.value = 'recognizing'
    await waitForAi(draft.id)
  } catch (e) {
    // 重试时沿用同一个幂等键：草稿其实已经建好的话，后端返回同一条
    step.value = 'capture'
    errorText.value = errorMessage(e, '上传失败，请重试')
  }
}

async function waitForAi(id: number): Promise<void> {
  const deadline = Date.now() + POLL_TIMEOUT_MS
  let current = report.value
  while (!disposed && current && current.status === 'AI_PENDING') {
    if (Date.now() > deadline) {
      aiTimedOut.value = true
      return
    }
    await sleep(POLL_INTERVAL_MS)
    current = await getReport(id, MAP_CRS)
    report.value = current
  }
  if (disposed || !current) {
    return
  }
  aiSeconds.value = (Date.now() - uploadStartedAt) / 1000
  if (current.crs !== MAP_CRS) {
    // 识别得快、一次也没轮询时，手里是建草稿返回的 WGS-84 坐标；核对位置的地图要 GCJ-02
    try {
      current = await getReport(id, MAP_CRS)
      report.value = current
    } catch {
      // 拿不到就不显示核对位置的地图，照常确认提交
    }
  }
  enterConfirm(current)
}

async function resumeWaiting(): Promise<void> {
  if (!report.value) {
    return
  }
  aiTimedOut.value = false
  try {
    await waitForAi(report.value.id)
  } catch (e) {
    aiTimedOut.value = true
    toast.error(errorMessage(e, '查询失败，请稍后再试'))
  }
}

function enterConfirm(r: ReportView): void {
  const suggested = r.ai && !r.ai.failed ? r.ai.typeCode : null
  typeCode.value = suggested ?? ''
  severityTouched.value = false
  severity.value = r.ai?.severity ?? selectedType.value?.defaultSeverity ?? 3
  step.value = 'confirm'
}

/** 点地图校正位置：离定位点太远的不收（多半点错了地方，后端也会拒绝）。 */
function onPickLocation(p: Point): void {
  const fixPoint = gnssPoint.value
  if (step.value !== 'confirm' || !fixPoint) {
    return
  }
  const d = distanceMeters(fixPoint, p)
  if (d > MAX_CORRECTION_M) {
    toast.warning(`离定位点约 ${distanceText(d)}，超过 ${MAX_CORRECTION_M} 米，请点障碍所在的地方`)
    return
  }
  corrected.value = p
}

function restoreFix(): void {
  corrected.value = null
}

/** 用户改了类型、又没手动调过严重度时，严重度跟着换成新类型的默认值。 */
function onTypeConfirm(): void {
  if (!severityTouched.value && selectedType.value) {
    severity.value = selectedType.value.defaultSeverity
  }
}

async function onSubmit(): Promise<void> {
  if (!report.value) {
    return
  }
  if (!typeCode.value) {
    toast.warning('请选择障碍类型')
    return
  }
  submitting.value = true
  try {
    const c = corrected.value
    result.value = await submitReport(report.value.id, {
      typeCode: typeCode.value,
      severity: severity.value,
      expectedEndDate: typeof expectedEnd.value === 'number' ? toDateString(expectedEnd.value) : undefined,
      ...(c ? { lng: c.lng, lat: c.lat, crs: MAP_CRS } : {}),
    })
    step.value = 'done'
  } catch (e) {
    toast.error(errorMessage(e, '提交失败，请重试'))
  } finally {
    submitting.value = false
  }
}

function reset(): void {
  step.value = 'capture'
  photoPath.value = ''
  report.value = null
  result.value = null
  aiSeconds.value = null
  aiTimedOut.value = false
  typeCode.value = ''
  expectedEnd.value = ''
  corrected.value = null
  errorText.value = ''
  idempotencyKey = ''
  // 人可能已经走开了，下一张重新定位
  fix.value = null
  locate()
}

function goMine(): void {
  uni.redirectTo({ url: '/pages/report/mine' })
}

/** 生效和待确认的事件会出现在地图上、参与路由和预警。 */
function isLive(status: string): boolean {
  return status === 'ACTIVE' || status === 'PENDING'
}
</script>

<template>
  <view class="page">
    <wd-toast />

    <view class="card">
      <text class="card-title">1. 拍下障碍</text>
      <image v-if="photoPath" class="photo" :src="photoPath" mode="aspectFit" />
      <wd-button v-if="step === 'capture'" type="primary" size="large" block @click="choosePhoto">
        {{ photoPath ? '重拍' : '拍照' }}
      </wd-button>
    </view>

    <view class="card">
      <text class="card-title">2. 位置</text>
      <text v-if="locating" class="muted">正在定位……</text>
      <text v-else-if="fix" class="muted">
        已定位{{ fix.accuracy != null ? `，精度约 ±${Math.round(fix.accuracy)} 米` : '' }}
      </text>
      <view v-else-if="locError" class="inline-row">
        <text class="error">{{ locError }}</text>
        <wd-button size="small" plain @click="locate">重新定位</wd-button>
      </view>
      <!-- 核对位置（FR-U03）：地图只是辅助，校正与否都有文字说明；读屏用户沿用定位点 -->
      <template v-if="step === 'confirm' && gnssPoint">
        <text class="muted small">定位偏了（比如偏到马路对面）时，点一下地图上障碍所在的地方；蓝色圆圈是定位的误差范围。</text>
        <RouteMap :points="locationPoints" :focus-box="locationFocus" :circle="accuracyCircle"
                  aria-label="障碍位置地图，可以点地图校正位置，位置说明在地图下方" @pick="onPickLocation" />
        <view class="inline-row" aria-live="polite">
          <text>{{ corrected ? `已校正到你点的位置，离定位点约 ${distanceText(movedMeters)}` : '用的是定位点' }}</text>
          <wd-button v-if="corrected" size="small" plain @click="restoreFix">恢复定位点</wd-button>
        </view>
      </template>
      <view v-if="DEV && !fix" class="manual">
        <text class="muted small">开发模式：没有定位时可手动填 WGS-84 坐标（正式版本不显示）</text>
        <wd-input v-model="manualLng" label="经度" label-width="56px" placeholder="例如 116.404" />
        <wd-input v-model="manualLat" label="纬度" label-width="56px" placeholder="例如 39.915" />
      </view>
    </view>

    <view v-if="errorText" class="card error-card">
      <text class="error">{{ errorText }}</text>
    </view>
    <view v-if="step === 'capture' && photoPath" class="actions">
      <wd-button type="primary" size="large" block :disabled="!canUpload" @click="startUpload">上传并识别</wd-button>
    </view>

    <view v-if="step === 'uploading' || step === 'recognizing'" class="card status">
      <wd-loading />
      <text class="status-text">{{ step === 'uploading' ? '正在上传照片……' : 'AI 正在识别……' }}</text>
      <view v-if="aiTimedOut" class="timeout">
        <text class="muted">识别比平时慢，可以继续等，也可以稍后在“我的上报”里查看。</text>
        <wd-button size="small" @click="resumeWaiting">继续等待</wd-button>
      </view>
    </view>

    <view v-if="step === 'confirm' && report" class="card">
      <text class="card-title">3. 确认识别结果</text>
      <view v-if="ai && !ai.failed" class="ai-box">
        <text class="ai-type">AI 识别：{{ aiTypeName || '没有给出类型' }}</text>
        <text>
          严重度 {{ ai.severity != null ? severityText(ai.severity) : '—' }} · 有障碍的概率
          {{ formatPercent(ai.obstacleProb) }}
        </text>
        <text v-if="ai.description" class="muted">{{ ai.description }}</text>
        <text v-if="ai.obstaclePresent === false" class="warn">AI 认为照片里可能没有障碍，请确认后再提交</text>
        <text class="muted small">
          AI 用时 {{ aiSeconds != null ? aiSeconds.toFixed(1) : '—' }} 秒（从开始上传算起）· 来源 {{ ai.provider ?? '—' }}
        </text>
      </view>
      <view v-else class="warn-box">
        <text>AI 暂时没有识别出来，请自己选择障碍类型。</text>
      </view>
      <wd-cell-group border>
        <wd-picker
          v-model="typeCode"
          :columns="typeColumns"
          label="障碍类型"
          label-width="96px"
          placeholder="请选择"
          @confirm="onTypeConfirm"
        />
        <wd-cell title="严重度" :value="severityText(severity)" />
        <view class="severity">
          <wd-radio-group v-model="severity" shape="button" inline @change="severityTouched = true">
            <wd-radio v-for="s in SEVERITIES" :key="s" :value="s">{{ s }} 级</wd-radio>
          </wd-radio-group>
        </view>
        <wd-datetime-picker
          v-model="expectedEnd"
          type="date"
          label="预计结束"
          label-width="96px"
          placeholder="可选，例如施工期限"
          :min-date="minEndDate"
          :max-date="maxEndDate"
          clearable
        />
      </wd-cell-group>
      <view class="actions">
        <wd-button type="primary" size="large" block :loading="submitting" @click="onSubmit">提交</wd-button>
      </view>
    </view>

    <view v-if="step === 'done' && result" class="card done">
      <text class="done-title">提交成功，谢谢你！</text>
      <!-- AI 识别失败的上报先进人工复核队列，审核通过前不融合（规划 v1.14），这时没有融合结果 -->
      <text v-if="!result.fusion" class="muted">
        AI 没能识别这张照片，你的上报已交给审核员确认，确认后会显示在地图上。可以在“我的上报”里看进度。
      </text>
      <template v-else>
        <text>{{ resultText }}</text>
        <text>
          事件状态：{{ EVENT_STATUS[result.fusion.eventStatus] ?? result.fusion.eventStatus }} · 当前可信度
          {{ formatPercent(result.fusion.credibility) }}
        </text>
        <text v-if="result.fusion.recurrenceCount >= 2" class="warn">
          这个位置已复发 {{ result.fusion.recurrenceCount }} 次，会被标为反复点位
        </text>
        <text v-if="!isLive(result.fusion.eventStatus)" class="muted">
          目前证据还不够，暂时不会显示在地图上，等更多人确认后再显示。
        </text>
        <text v-else-if="result.reviewReasons.length > 0" class="muted">审核员还会复核这条上报。</text>
      </template>
      <view class="actions">
        <wd-button type="primary" size="large" block @click="reset">再拍一张</wd-button>
      </view>
      <view class="actions">
        <wd-button size="large" block plain @click="goMine">查看我的上报</wd-button>
      </view>
    </view>
  </view>
</template>

<style lang="scss" scoped>
.page {
  padding: 12px 12px 32px;
}

.card {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin-bottom: 12px;
  padding: 14px;
  border-radius: 10px;
  background: #fff;
}

.card-title {
  font-size: 17px;
  font-weight: 600;
}

.photo {
  width: 100%;
  height: 220px;
  border-radius: 8px;
  background: #f0f1f3;
}

.muted {
  color: #5c6370;
  font-size: 14px;
}

.small {
  font-size: 13px;
}

.error {
  color: #c4302b;
  font-size: 15px;
}

.warn {
  color: #a35a00;
  font-size: 15px;
}

.inline-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.manual {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.error-card {
  background: #fff1f0;
}

.actions {
  margin: 12px 0 0;
}

.status {
  align-items: center;
}

.status-text {
  font-size: 16px;
}

.timeout {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
}

.ai-box {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 12px;
  border-radius: 8px;
  background: #eef5ff;
}

.ai-type {
  font-size: 17px;
  font-weight: 600;
}

.warn-box {
  padding: 12px;
  border-radius: 8px;
  background: #fff7e6;
  color: #8a5a00;
}

.severity {
  padding: 4px 16px 12px;
}

.done-title {
  font-size: 20px;
  font-weight: 600;
  color: #18794e;
}
</style>
