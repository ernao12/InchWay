<script setup lang="ts">
import { onShow } from '@dcloudio/uni-app'
import { computed, ref } from 'vue'
import { fetchMe, logout } from '../../api'
import { nearbyEvents } from '../../api/event'
import { errorMessage } from '../../api/http'
import { fetchZones } from '../../api/route'
import type { NearbyEvent, PilotZoneView, UserView } from '../../api/types'
import RouteMap, { type MapPoint } from '../../components/RouteMap.vue'
import { formatPercent } from '../../utils/format'
import { invalidateConsentCache } from '../../utils/consent'
import { EVENT_STATUS, distanceText, severityColor, severityText } from '../../utils/labels'
import { locateGcj } from '../../utils/location'
import { clearSession, getUser, requireLogin, saveUser } from '../../utils/session'

// 规划 §7.4：首页 = 附近障碍（FR-U05）+ 随手拍大按钮。定位只在用户点按钮时取（位置是个人信息，SEC-05）
const NEARBY_RADIUS_M = 500
const MAX_RADIUS_M = 2000

interface Center {
  lng: number
  lat: number
  /** 我的位置 / 某个试点片区 */
  label: string
  /** 半径（米）：我的位置 500 米；片区按片区大小 */
  radius: number
  mine: boolean
  accuracy?: number
}

const user = ref<UserView | null>(null)
const center = ref<Center | null>(null)
const events = ref<NearbyEvent[]>([])
const zones = ref<PilotZoneView[]>([])
const focusBox = ref<number[] | null>(null)
const locating = ref(false)
const loading = ref(false)
const nearbyError = ref('')

onShow(() => {
  if (requireLogin()) {
    user.value = getUser()
    // 角色可能在后台改过（志愿者申请通过、被停用），回到首页时刷新一下
    fetchMe()
      .then((me) => {
        saveUser(me)
        user.value = me
      })
      .catch(() => {
        // 网络不好时先用缓存
      })
    loadZones()
    // 从详情页反馈回来时刷新可信度和状态
    if (center.value) {
      loadNearby(false)
    }
  }
})

const pendingCount = computed(() => events.value.filter((e) => e.status === 'PENDING').length)

const summary = computed(() => {
  const c = center.value
  if (!c) return ''
  const where = c.mine ? `你附近 ${distanceText(c.radius)}内` : `${c.label}`
  if (events.value.length === 0) return `${where}没有障碍事件`
  const pending = pendingCount.value ? `，其中 ${pendingCount.value} 处待确认` : ''
  return `${where}有 ${events.value.length} 处障碍${pending}`
})

const mapPoints = computed<MapPoint[]>(() => {
  const points: MapPoint[] = []
  const c = center.value
  if (c?.mine) points.push({ id: 0, lng: c.lng, lat: c.lat, kind: 'from', label: '我的位置' })
  for (const e of events.value) {
    const pending = e.status === 'PENDING'
    points.push({
      id: e.id,
      lng: e.lng,
      lat: e.lat,
      kind: pending ? 'pending' : 'active',
      severity: e.severity,
      label: `${e.typeName} ${e.severity} 级${pending ? '（待确认）' : ''}`,
    })
  }
  return points
})

async function loadZones(): Promise<void> {
  if (zones.value.length) return
  try {
    zones.value = await fetchZones()
  } catch {
    // 片区只是“看看试点”的入口，拿不到不影响定位查看
  }
}

async function locateAndLoad(): Promise<void> {
  locating.value = true
  nearbyError.value = ''
  try {
    const fix = await locateGcj()
    center.value = { ...fix, label: '我的位置', radius: NEARBY_RADIUS_M, mine: true }
    await loadNearby(true)
  } catch (e) {
    nearbyError.value = e instanceof Error ? e.message : '定位失败'
  } finally {
    locating.value = false
  }
}

/** 看某个试点片区：以片区中心查，半径盖住整个片区。 */
async function showZone(z: PilotZoneView): Promise<void> {
  const halfDiagonal = Math.hypot((z.east - z.west) * 85_000, (z.north - z.south) * 111_000) / 2
  center.value = {
    lng: (z.west + z.east) / 2,
    lat: (z.south + z.north) / 2,
    label: z.name,
    radius: Math.min(MAX_RADIUS_M, Math.max(NEARBY_RADIUS_M, halfDiagonal)),
    mine: false,
  }
  nearbyError.value = ''
  await loadNearby(false)
  focusBox.value = [z.west, z.south, z.east, z.north]
}

async function loadNearby(refocus: boolean): Promise<void> {
  const c = center.value
  if (!c) return
  loading.value = true
  try {
    events.value = await nearbyEvents(c.lng, c.lat, c.radius)
    if (refocus && c.mine) {
      // 框住我的位置周围 500 米
      const dLng = c.radius / 85_000
      const dLat = c.radius / 111_000
      focusBox.value = [c.lng - dLng, c.lat - dLat, c.lng + dLng, c.lat + dLat]
    }
  } catch (e) {
    nearbyError.value = errorMessage(e, '读取附近障碍失败，请稍后再试')
  } finally {
    loading.value = false
  }
}

function eventAria(e: NearbyEvent): string {
  const from = center.value?.mine ? '离你' : '离片区中心'
  const repeat = e.recurrenceCount >= 2 ? '，这个位置反复出现' : ''
  return `${e.typeName}，${EVENT_STATUS[e.status] ?? e.status}，${severityText(e.severity)}，可信度 ${formatPercent(e.credibility)}，`
    + `${from}约 ${distanceText(e.distanceM)}${repeat}。点按查看详情，告诉我们它还在不在`
}

function openEvent(id: number): void {
  if (id > 0) uni.navigateTo({ url: `/pages/event/detail?id=${id}` })
}

function goCreate(): void {
  uni.navigateTo({ url: '/pages/report/create' })
}

function goMine(): void {
  uni.navigateTo({ url: '/pages/report/mine' })
}

function goConsents(): void {
  uni.navigateTo({ url: '/pages/privacy/consents' })
}

function goVolunteer(): void {
  uni.navigateTo({ url: '/pages/volunteer/home' })
}

function goRoute(): void {
  uni.navigateTo({ url: '/pages/route/plan' })
}

function goApply(): void {
  uni.navigateTo({ url: '/pages/volunteer/apply' })
}

async function onLogout(): Promise<void> {
  try {
    await logout()
  } catch {
    // 令牌已失效也照样退出
  }
  clearSession()
  invalidateConsentCache()
  uni.reLaunch({ url: '/pages/login/login' })
}
</script>

<template>
  <view class="page">
    <view class="greeting">
      <text class="hello">你好，{{ user?.displayName ?? '' }}</text>
      <text class="sub">盲道被占、坡道被堵、电梯停用……拍下来，就能帮到需要的人。</text>
    </view>
    <button class="big-action" hover-class="big-action--pressed" @click="goCreate">
      <text class="big-title">随手拍</text>
      <text class="big-sub">拍照 → AI 识别 → 确认提交</text>
    </button>

    <view class="card nearby">
      <text class="card-title" role="heading">附近障碍</text>
      <text v-if="!center" class="muted">看看附近哪里有障碍；路过时告诉我们它还在不在，帮大家把地图保持新鲜。</text>
      <wd-button block :loading="locating" @click="locateAndLoad">
        {{ center?.mine ? '重新定位' : '定位，看看附近' }}
      </wd-button>
      <view v-if="zones.length" class="zones">
        <text class="muted">或看看试点片区：</text>
        <text v-for="z in zones" :key="z.code" class="zone-link" role="button" @click="showZone(z)">{{ z.name }}</text>
      </view>
      <text v-if="nearbyError" class="error" role="alert">{{ nearbyError }}</text>

      <template v-if="center">
        <RouteMap :points="mapPoints" :focus-box="focusBox" aria-label="附近障碍地图，文字列表在地图下方"
                  @select="openEvent" />
        <view class="legend" aria-hidden="true">
          <text class="legend-item"><text class="dot solid" />生效</text>
          <text class="legend-item"><text class="dot hollow" />待确认</text>
          <text class="legend-item">颜色表示严重度：灰 1–2 级、黄 3 级、橙 4 级、红 5 级</text>
        </view>
        <text class="summary" aria-live="polite">{{ loading ? '正在读取…' : summary }}</text>
        <text v-if="center.mine && center.accuracy" class="muted">定位精度约 {{ Math.round(center.accuracy) }} 米</text>
        <view class="event-list" role="list">
          <view v-for="e in events" :key="e.id" class="event-item" role="listitem" :aria-label="eventAria(e)"
                hover-class="event-item--pressed" @click="openEvent(e.id)">
            <text class="marker" :class="{ hollow: e.status === 'PENDING' }"
                  :style="e.status === 'PENDING' ? { borderColor: severityColor(e.severity) } : { background: severityColor(e.severity), borderColor: severityColor(e.severity) }"
                  aria-hidden="true" />
            <view class="event-main" aria-hidden="true">
              <text class="event-name">{{ e.typeName }}</text>
              <text class="event-meta">
                {{ EVENT_STATUS[e.status] ?? e.status }} · {{ severityText(e.severity) }} · 可信度 {{ formatPercent(e.credibility) }}
                <template v-if="e.recurrenceCount >= 2"> · 反复出现</template>
              </text>
            </view>
            <text class="event-dist" aria-hidden="true">{{ distanceText(e.distanceM) }}</text>
          </view>
        </view>
      </template>
    </view>

    <wd-cell-group border>
      <wd-cell v-if="user?.role === 'VOLUNTEER'" title="志愿者模式" label="上线后接收附近的求助" is-link @click="goVolunteer" />
      <wd-cell v-if="user?.role === 'PUBLIC'" title="成为志愿者" label="帮附近的视障、轮椅用户过街、找出入口" is-link @click="goApply" />
      <wd-cell title="无障碍路线" label="按轮椅、婴儿车、视障等出行方式绕开障碍；去地铁站时推荐出入口" is-link @click="goRoute" />
      <wd-cell title="我的上报" is-link @click="goMine" />
      <wd-cell title="隐私与授权" label="管理敏感个人信息的单独同意与撤回" is-link @click="goConsents" />
      <wd-cell title="退出登录" is-link @click="onLogout" />
    </wd-cell-group>
  </view>
</template>

<style lang="scss" scoped>
.page {
  padding: 24px 16px;
}

.greeting {
  display: flex;
  flex-direction: column;
  margin-bottom: 20px;
}

.hello {
  font-size: 22px;
  font-weight: 600;
}

.sub {
  margin-top: 6px;
  color: #5c6370;
  font-size: 15px;
}

/* 大按钮：触控区域足够大，读屏会把它读成按钮 */
.big-action {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  height: 160px;
  margin: 0 0 20px;
  padding: 0;
  border: none;
  border-radius: 12px;
  background: #1f6feb;
  color: #fff;
  line-height: 1.4;
}

.big-action::after {
  border: none;
}

.big-action--pressed {
  background: #1859c4;
}

.big-title {
  font-size: 30px;
  font-weight: 600;
}

.big-sub {
  margin-top: 6px;
  font-size: 15px;
  opacity: 0.9;
}

.card {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin-bottom: 20px;
  padding: 16px;
  border-radius: 12px;
  background: #fff;
}

.card-title {
  font-size: 18px;
  font-weight: 600;
}

.muted {
  color: #5c6370;
  font-size: 14px;
}

.error {
  color: #b4231e;
  font-size: 14px;
}

.zones {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px 12px;
}

.zone-link {
  padding: 6px 0;
  color: #1c5cab;
  font-size: 15px;
  text-decoration: underline;
}

.legend {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 14px;
  color: #5c6370;
  font-size: 13px;
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.dot {
  display: inline-block;
  width: 10px;
  height: 10px;
  border: 2px solid #e67e22;
  border-radius: 50%;
}

.dot.solid {
  background: #e67e22;
}

.dot.hollow {
  background: #fff;
}

.summary {
  font-size: 16px;
  font-weight: 500;
}

.event-list {
  display: flex;
  flex-direction: column;
}

.event-item {
  display: flex;
  align-items: center;
  gap: 12px;
  min-height: 56px;
  padding: 8px 0;
  border-top: 1px solid #eef0f3;
}

.event-item--pressed {
  background: #f5f6f8;
}

.marker {
  flex: none;
  width: 14px;
  height: 14px;
  border: 3px solid #e67e22;
  border-radius: 50%;
  box-sizing: border-box;
}

.marker.hollow {
  background: #fff;
}

.event-main {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-width: 0;
}

.event-name {
  font-size: 16px;
  font-weight: 500;
}

.event-meta {
  color: #5c6370;
  font-size: 13px;
}

.event-dist {
  flex: none;
  color: #1f2329;
  font-size: 14px;
}
</style>
