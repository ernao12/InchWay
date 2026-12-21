<script setup lang="ts">
import { onHide, onShow, onUnload } from '@dcloudio/uni-app'
import { computed, ref, watch } from 'vue'
import { useToast } from 'wot-design-uni'
import { errorMessage } from '../../api/http'
import { fetchStations, fetchZones, planRoute, suggestPlaces } from '../../api/route'
import type { PilotZoneView, PlaceSuggestion, Profile, RoutePlan, StationView } from '../../api/types'
import RouteMap, { type MapPoint } from '../../components/RouteMap.vue'
import ConsentDialog from '../../components/ConsentDialog.vue'
import { ROUTE_PROFILE_KEY, ensureConsent, isConsentError, isSensitiveProfile } from '../../utils/consent'
import { EDGE_TYPE_LABEL, PROFILES } from '../../utils/labels'
import { locateGcj } from '../../utils/location'
import { buildSteps } from '../../utils/routeSteps'
import { requireLogin } from '../../utils/session'
import { setSpeechEnabled, speak, speakAll, speechEnabled, speechSupported, stopSpeaking } from '../../utils/speech'

/*
 * 画像化路线（FR-U07，规划 §7.4）：选出行方式和起终点，规划避开障碍的路线，和普通最短路对比；
 * 终点是地铁站时按出行方式推荐出入口并说明理由。路线只在试点片区内规划（v1.28）。
 * 文字说明是主体，地图是辅助：读屏用户不看地图也能知道路线怎么走、避开了什么。
 * 逐段说明把路线拆成几句话（utils/routeSteps.ts）；语音播报打开时（视障画像默认打开），规划完自动念概要和逐段说明，
 * H5 用浏览器的语音合成，小程序交给系统读屏（utils/speech.ts）。
 */
interface Place {
  lng: number
  lat: number
  label: string
}

const PROFILE_KEY = ROUTE_PROFILE_KEY
const PROFILE_DECLINED_TIP = '未同意“残障状况与出行画像”，可以改用婴儿车或拉杆箱画像'

const toast = useToast()
const profile = ref<Profile>((uni.getStorageSync(PROFILE_KEY) as Profile) || 'WC_M')
const from = ref<Place | null>(null)
const to = ref<Place | null>(null)
const stationName = ref<string | null>(null)
const pickMode = ref<'from' | 'to' | null>(null)
const keyword = ref('')
const suggestions = ref<PlaceSuggestion[]>([])
const stations = ref<StationView[]>([])
const zones = ref<PilotZoneView[]>([])
const focusBox = ref<number[] | null>(null)
const plan = ref<RoutePlan | null>(null)
const planning = ref(false)
const locating = ref(false)
const errorText = ref('')
let searchTimer: ReturnType<typeof setTimeout> | null = null
let searchSeq = 0

const canPlan = computed(() => from.value !== null && (to.value !== null || stationName.value !== null))
const destinationText = computed(() => stationName.value ?? to.value?.label ?? '')

/** 地图上的点：起点、终点（去地铁站时取路线终点）、路线上的事件、避开的事件。 */
const mapPoints = computed<MapPoint[]>(() => {
  const pts: MapPoint[] = []
  if (from.value) pts.push({ id: 1, ...from.value, kind: 'from', label: '起点' })
  const routePath = plan.value?.route?.path ?? []
  const routeEnd = routePath.length ? routePath[routePath.length - 1] : undefined
  if (to.value) pts.push({ id: 2, ...to.value, kind: 'to', label: '终点' })
  else if (stationName.value && routeEnd) pts.push({ id: 2, lng: routeEnd[0], lat: routeEnd[1], kind: 'to', label: stationName.value })
  plan.value?.route?.events.forEach((e, i) => pts.push({ id: 100 + i, lng: e.lng, lat: e.lat, kind: 'event', label: e.typeName }))
  plan.value?.avoidedEvents.forEach((e, i) => pts.push({ id: 200 + i, lng: e.lng, lat: e.lat, kind: 'avoided', label: `已避开：${e.typeName}` }))
  // 走不通时没有“避开”可言：标出最短路上的障碍，配合上面的原因说明
  if (plan.value && !plan.value.route) {
    plan.value.shortest?.events.forEach((e, i) => pts.push({ id: 300 + i, lng: e.lng, lat: e.lat, kind: 'event', label: `最短路上：${e.typeName}` }))
  }
  return pts
})

/** 普通最短路和画像路线一样时不再画。 */
const shortestPath = computed(() => {
  const p = plan.value
  if (!p?.shortest || !p.route) return p?.shortest?.path ?? null
  return Math.abs(p.shortest.lengthM - p.route.lengthM) < 1 ? null : p.shortest.path
})

/** 沿途统计：过街（有信号灯的）、台阶、坡道、电梯、扶梯、最大坡度。 */
const along = computed(() => {
  const segs = plan.value?.route?.segments ?? []
  const count = (t: string) => segs.filter((s) => s.edgeType === t).length
  const crossings = count('CROSSING')
  const signalled = segs.filter((s) => s.edgeType === 'CROSSING' && s.signal).length
  const maxSlope = Math.max(0, ...segs.map((s) => Math.abs(s.slopePct ?? 0)))
  const parts: string[] = []
  if (crossings) parts.push(`过街 ${crossings} 处${signalled ? `（${signalled} 处有信号灯）` : ''}`)
  for (const t of ['STAIRS', 'RAMP', 'ELEVATOR', 'ESCALATOR']) {
    const n = count(t)
    if (n) parts.push(`${EDGE_TYPE_LABEL[t]} ${n} 处`)
  }
  if (maxSlope >= 1) parts.push(`最大坡度 ${maxSlope.toFixed(1)}%`)
  return parts.length ? parts.join('、') : '没有过街、台阶和明显的坡'
})

const detour = computed(() => {
  const p = plan.value
  if (!p?.route || !p.shortest) return ''
  const diff = p.route.lengthM - p.shortest.lengthM
  return diff < 1 ? '和普通最短路一样' : `比普通最短路多走 ${formatLength(diff)}`
})

const canSpeak = speechSupported()
const speechOn = ref(speechEnabled(profile.value))

/** 逐段说明：终点是地铁站时说站名。 */
const steps = computed(() => {
  const r = plan.value?.route
  const entrance = stationName.value ? (plan.value?.station?.chosenCode ?? null) : null
  return r ? buildSteps(r.path, r.segments, r.events, stationName.value ?? '终点', entrance) : []
})

/** 概要：先说结论（多长、多绕多少），再说沿途、避开了什么、还剩什么。和结果卡片上的文字一致。 */
const summary = computed(() => {
  const p = plan.value
  if (!p) return ''
  if (!p.route) return `走不通。${p.unreachableReason ?? ''}`
  const parts = [`${profileLabel(p.profile)}路线 ${formatLength(p.route.lengthM)}，${detour.value}`, `沿途：${along.value}`]
  if (p.avoidedEvents.length) parts.push(`已避开：${p.avoidedEvents.map((e) => e.typeName).join('、')}`)
  if (p.route.events.length) {
    parts.push(`路线上还有：${p.route.events.map((e) => `${e.typeName}${e.status === 'ACTIVE' ? '' : '（待确认）'}`).join('、')}`)
  }
  if (p.station) parts.push(`${p.station.stationName}：${p.station.reason}`)
  return `${parts.join('。')}。`
})

function onSwitch(e: { value: unknown }): void {
  const on = e.value === true
  speechOn.value = on
  setSpeechEnabled(on)
  if (on) speak('语音播报已打开')
}

function speakStep(text: string): void {
  if (canSpeak) speak(text)
}

function speakRoute(): void {
  if (!summary.value) return
  speakAll([summary.value, ...steps.value.map((s, i) => `第 ${i + 1} 步，${s.text}`)])
}

onShow(() => {
  if (!requireLogin()) return
  const stored = uni.getStorageSync(PROFILE_KEY) as Profile | ''
  if (stored && stored !== profile.value) {
    plan.value = null
    profile.value = stored
  }
  void loadMeta()
})

onHide(stopSpeaking)
onUnload(stopSpeaking)

async function loadMeta(): Promise<void> {
  try {
    const [s, z] = await Promise.all([fetchStations(), fetchZones()])
    stations.value = s
    zones.value = z
    if (!from.value && !plan.value && z.length) {
      showZone(z.find((x) => x.code === 'HUAZHUANG') ?? z[0])
    }
  } catch (e) {
    errorText.value = errorMessage(e, '读取试点片区失败')
  }
}

function showZone(z: PilotZoneView): void {
  focusBox.value = [z.west, z.south, z.east, z.north]
}

watch(profile, (p) => {
  uni.setStorageSync(PROFILE_KEY, p)
  // 没手动设置过播报开关时，跟着画像走：视障打开，其他关闭
  speechOn.value = speechEnabled(p)
  if (plan.value && canPlan.value) void doPlan()
})

async function useMyLocation(): Promise<void> {
  locating.value = true
  try {
    const fix = await locateGcj()
    from.value = { ...fix, label: '我的位置' }
    plan.value = null
  } catch (e) {
    toast.error(e instanceof Error ? e.message : '定位失败')
  } finally {
    locating.value = false
  }
}

function startPick(which: 'from' | 'to'): void {
  pickMode.value = pickMode.value === which ? null : which
  if (pickMode.value) toast.show(which === 'from' ? '在地图上点一下起点' : '在地图上点一下终点')
}

function onPick(p: { lng: number; lat: number }): void {
  if (pickMode.value === 'from') {
    from.value = { ...p, label: '地图上选的起点' }
  } else if (pickMode.value === 'to') {
    to.value = { ...p, label: '地图上选的终点' }
    stationName.value = null
  } else {
    return
  }
  pickMode.value = null
  plan.value = null
}

/** 作废还没发出或还没回来的搜索：地点接口慢时，旧结果不能盖掉新的。 */
function cancelSearch(): void {
  if (searchTimer) clearTimeout(searchTimer)
  searchTimer = null
  searchSeq++
}

function onKeyword(value: string): void {
  keyword.value = value
  cancelSearch()
  const q = value.trim()
  if (q) searchTimer = setTimeout(() => void search(q), 350)
  else suggestions.value = []
}

async function search(q: string): Promise<void> {
  const seq = ++searchSeq
  try {
    const result = await suggestPlaces(q, from.value ?? undefined)
    if (seq !== searchSeq) return
    suggestions.value = result
    if (result.length === 0) toast.show('没找到这个地点，换个说法试试')
  } catch (e) {
    if (seq !== searchSeq) return
    suggestions.value = []
    toast.error(errorMessage(e, '地点搜索失败'))
  }
}

function choosePlace(s: PlaceSuggestion): void {
  cancelSearch()
  to.value = { lng: s.lng, lat: s.lat, label: s.name }
  stationName.value = null
  keyword.value = s.name
  suggestions.value = []
  plan.value = null
}

function chooseStation(name: string): void {
  cancelSearch()
  stationName.value = name
  to.value = null
  keyword.value = ''
  suggestions.value = []
  plan.value = null
}

async function doPlan(): Promise<void> {
  if (!from.value || (!to.value && !stationName.value)) return
  planning.value = true
  errorText.value = ''
  const requestBody = {
    from: { lng: from.value.lng, lat: from.value.lat },
    to: to.value ? { lng: to.value.lng, lat: to.value.lat } : null,
    stationName: stationName.value,
    profile: profile.value,
  }
  try {
    if (isSensitiveProfile(profile.value)) {
      const agreed = await ensureConsent('PROFILE')
      if (!agreed) {
        errorText.value = PROFILE_DECLINED_TIP
        if (speechOn.value) speak(errorText.value)
        return
      }
    }
    try {
      plan.value = await planRoute(requestBody)
    } catch (e) {
      if (isConsentError(e, 'PROFILE')) {
        const agreed = await ensureConsent('PROFILE', true)
        if (!agreed) {
          errorText.value = PROFILE_DECLINED_TIP
          if (speechOn.value) speak(errorText.value)
          return
        }
        plan.value = await planRoute(requestBody)
      } else {
        throw e
      }
    }
    if (speechOn.value) speakRoute()
  } catch (e) {
    plan.value = null
    errorText.value = errorMessage(e, '规划失败，请稍后再试')
    if (speechOn.value) speak(errorText.value)
  } finally {
    planning.value = false
  }
}

function formatLength(m: number): string {
  return m >= 1000 ? `${(m / 1000).toFixed(1)} 公里` : `${Math.round(m)} 米`
}

function profileLabel(p: string): string {
  return PROFILES.find((x) => x.value === p)?.label ?? p
}
</script>

<template>
  <view class="page">
    <wd-toast />
    <ConsentDialog />

    <view class="card">
      <text class="label">出行方式</text>
      <wd-radio-group v-model="profile" shape="button" inline>
        <wd-radio v-for="p in PROFILES" :key="p.value" :value="p.value">{{ p.label }}</wd-radio>
      </wd-radio-group>
      <view v-if="canSpeak" class="speech-row">
        <view class="speech-text">
          <text class="label">语音播报</text>
          <text class="muted">规划完自动念路线和逐段说明，用手机自带的语音合成</text>
        </view>
        <wd-switch v-model="speechOn" aria-label="语音播报" @change="onSwitch" />
      </view>
      <text v-else class="muted">小程序里请打开系统读屏（旁白或 TalkBack），路线说明会自动朗读</text>
    </view>

    <view class="card">
      <text class="label">起点</text>
      <text class="value">{{ from?.label ?? '还没选' }}</text>
      <view class="row">
        <wd-button size="small" :loading="locating" @click="useMyLocation">我的位置</wd-button>
        <wd-button size="small" :plain="pickMode !== 'from'" @click="startPick('from')">
          {{ pickMode === 'from' ? '点地图选起点…' : '在地图上选' }}
        </wd-button>
      </view>

      <text class="label gap">终点</text>
      <text class="value">{{ destinationText || '还没选' }}</text>
      <wd-input :model-value="keyword" placeholder="搜地点，如“花庄地铁站”" clearable @update:model-value="onKeyword" />
      <view v-if="suggestions.length" class="suggest" role="list">
        <view v-for="s in suggestions" :key="`${s.name}-${s.lng}`" class="suggest-item" role="listitem" @click="choosePlace(s)">
          <text class="s-name">{{ s.name }}</text>
          <text class="muted">{{ [s.district, s.address].filter(Boolean).join(' · ') }}</text>
        </view>
      </view>
      <view class="row">
        <wd-button v-for="s in stations" :key="s.stationName" size="small" :plain="stationName !== s.stationName"
                   @click="chooseStation(s.stationName)">
          去{{ s.stationName }}
        </wd-button>
        <wd-button size="small" :plain="pickMode !== 'to'" @click="startPick('to')">
          {{ pickMode === 'to' ? '点地图选终点…' : '在地图上选' }}
        </wd-button>
      </view>
    </view>

    <RouteMap :route-path="plan?.route?.path ?? null" :shortest-path="shortestPath" :points="mapPoints"
              :focus-box="focusBox" @pick="onPick" />

    <view v-if="zones.length" class="zones">
      <text class="muted">路线只在试点片区内规划：</text>
      <text v-for="z in zones" :key="z.code" class="zone-link" @click="showZone(z)">{{ z.name }}</text>
    </view>

    <wd-button type="primary" size="large" block :disabled="!canPlan" :loading="planning" @click="doPlan">
      规划路线
    </wd-button>

    <view v-if="errorText" class="card warn" role="alert">
      <text>{{ errorText }}</text>
    </view>

    <template v-if="plan">
      <view v-if="plan.route" class="card result" aria-live="polite">
        <text class="title">{{ profileLabel(plan.profile) }}路线 {{ formatLength(plan.route.lengthM) }}</text>
        <text class="muted">{{ detour }}</text>
        <text class="line">沿途：{{ along }}</text>
        <text v-if="plan.avoidedEvents.length" class="line">
          已避开：{{ plan.avoidedEvents.map((e) => e.typeName).join('、') }}
        </text>
        <text v-if="plan.route.events.length" class="line warn-text">
          路线上还有：{{ plan.route.events.map((e) => `${e.typeName}${e.status === 'ACTIVE' ? '' : '（待确认）'}`).join('、') }}
        </text>
      </view>
      <view v-else class="card warn" role="alert">
        <text class="title">走不通</text>
        <text>{{ plan.unreachableReason }}</text>
      </view>

      <view v-if="steps.length" class="card">
        <view class="steps-head">
          <text class="title">逐段说明</text>
          <view v-if="canSpeak" class="row">
            <wd-button size="small" @click="speakRoute">从头播报</wd-button>
            <wd-button size="small" plain @click="stopSpeaking">停止</wd-button>
          </view>
        </view>
        <view class="steps" role="list">
          <view v-for="(s, i) in steps" :key="i" class="step" role="listitem"
                :aria-label="`第 ${i + 1} 步，${s.text}`" @click="speakStep(s.text)">
            <text class="step-no">{{ i + 1 }}</text>
            <text class="line">{{ s.text }}</text>
          </view>
        </view>
        <text v-if="canSpeak" class="muted">点某一步只念这一步</text>
      </view>

      <view v-if="plan.station" class="card">
        <text class="title">{{ plan.station.stationName }}</text>
        <text class="line">{{ plan.station.reason }}</text>
        <view v-for="o in plan.station.entrances" :key="o.code" class="entrance">
          <text class="e-code" :class="{ ok: o.reachable }">{{ o.code }} 口</text>
          <text class="muted">{{ o.reachable ? '能走' : '走不通' }} · {{ o.notes.join('；') }}</text>
        </view>
      </view>
    </template>

    <text class="foot">路网数据 © OpenStreetMap contributors；地铁出入口设施来自公开信息。</text>
  </view>
</template>

<style lang="scss" scoped>
.page {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 16px;
}

.card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 16px;
  background: #fff;
  border-radius: 12px;
}

.label {
  font-size: 15px;
  font-weight: 600;
  color: #0b0b0b;
}

.label.gap {
  margin-top: 8px;
}

.value {
  font-size: 15px;
  color: #1c5cab;
}

.row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.suggest {
  display: flex;
  flex-direction: column;
  border: 1px solid #e5e6eb;
  border-radius: 8px;
}

.suggest-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 10px 12px;
  border-bottom: 1px solid #f0f1f3;
}

.s-name {
  font-size: 15px;
  color: #0b0b0b;
}

.zones {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 12px;
  font-size: 13px;
}

.zone-link {
  color: #1c5cab;
  text-decoration: underline;
}

.result {
  border-left: 6px solid #1c5cab;
}

.title {
  font-size: 18px;
  font-weight: 600;
  color: #0b0b0b;
}

.line {
  font-size: 15px;
  color: #0b0b0b;
}

.warn {
  border-left: 6px solid #c98500;
}

.warn-text {
  color: #8a5a00;
}

.entrance {
  display: flex;
  gap: 8px;
  align-items: baseline;
}

.speech-row {
  display: flex;
  gap: 12px;
  align-items: center;
  justify-content: space-between;
  margin-top: 8px;
}

.speech-text {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 2px;
}

.steps-head {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  justify-content: space-between;
}

.steps {
  display: flex;
  flex-direction: column;
}

.step {
  display: flex;
  gap: 10px;
  align-items: flex-start;
  padding: 10px 0;
  border-bottom: 1px solid #f0f1f3;
}

.step:last-child {
  border-bottom: none;
}

.step-no {
  flex: none;
  width: 24px;
  height: 24px;
  font-size: 13px;
  font-weight: 600;
  line-height: 24px;
  color: #fff;
  text-align: center;
  background: #1c5cab;
  border-radius: 12px;
}

.e-code {
  min-width: 36px;
  font-size: 15px;
  font-weight: 600;
  color: #b4231e;
}

.e-code.ok {
  color: #157a55;
}

.muted {
  font-size: 13px;
  color: #52514e;
}

.foot {
  font-size: 12px;
  color: #6b6a66;
}
</style>
