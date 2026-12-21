<script setup lang="ts">
import { onHide, onShow, onUnload } from '@dcloudio/uni-app'
import { computed, ref } from 'vue'
import { useToast } from 'wot-design-uni'
import {
  acceptHelp,
  arriveHelp,
  cancelHelp,
  currentHelp,
  finishHelp,
  goOffline,
  goOnline,
  nearbyHelps,
  presence,
  shareLocation,
  type Fix,
} from '../../api/help'
import { errorMessage } from '../../api/http'
import type { HelpView } from '../../api/types'
import ConsentDialog from '../../components/ConsentDialog.vue'
import { ensureConsent, invalidateConsentCache, isConsentError } from '../../utils/consent'
import { HelpSocket, type PushMessage } from '../../utils/helpSocket'
import { locateOnce } from '../../utils/location'
import { getUser, requireLogin } from '../../utils/session'
import { setSpeechEnabled, speak, speechEnabled, speechSupported, stopSpeaking } from '../../utils/speech'

/*
 * 志愿者模式（FR-U08，规划 §7.4）：上线后每 10 秒上报一次位置（后端 60 秒没收到算下线），
 * 附近有求助时推送过来（WebSocket；断线时轮询附近求助兜底），接单后每 5 秒共享位置，相距 15 米内后端自动判定到达。
 * 小程序切到后台推送会断开，在线期间要保持本页在前台。
 * 打开语音提醒后（H5，和路线页共用一个开关），新求助、取消、结束、到达都念出来，不用一直盯着屏幕。
 */
interface Incoming {
  id: number
  needLabel: string
  note: string | null
  distanceM: number
}

const HEARTBEAT_MS = 10_000
const SHARE_MS = 5_000
const POLL_EVERY = 3
const STATUS_TEXT: Record<string, string> = {
  BROADCASTING: '等待接单',
  MATCHED: '已接单，正在前往',
  IN_SERVICE: '已到达，服务中',
  FINISHED: '已结束',
  CANCELLED: '已取消',
  ESCALATED: '无人接单',
}

const toast = useToast()
const canSpeak = speechSupported()
const speechOn = ref(speechEnabled())

/** 语音提醒打开时念出来；小程序没有语音合成，靠振动和 aria-live 区域。 */
function announce(text: string): void {
  if (canSpeak && speechOn.value) speak(text)
}

function onSwitch(e: { value: unknown }): void {
  speechOn.value = e.value === true
  setSpeechEnabled(speechOn.value)
  if (speechOn.value) speak('语音提醒已打开')
}
const isVolunteer = ref(false)
const online = ref(false)
const connected = ref(false)
const incoming = ref<Incoming[]>([])
const active = ref<HelpView | null>(null)
const liveDistance = ref<number | null>(null)
const busy = ref(false)
const note = ref('')

const socket = new HelpSocket()
let unsubscribe: (() => void) | null = null
let heartbeatTimer: ReturnType<typeof setInterval> | null = null
let shareTimer: ReturnType<typeof setInterval> | null = null
let beats = 0

const distanceText = computed(() => {
  const d = liveDistance.value ?? active.value?.distanceM ?? null
  return d === null ? '对方位置还没共享' : `相距约 ${Math.round(d)} 米`
})

onShow(() => {
  if (!requireLogin()) {
    return
  }
  isVolunteer.value = getUser()?.role === 'VOLUNTEER'
  if (isVolunteer.value) {
    void restore()
  }
})

onHide(stopAll)
onUnload(stopAll)

async function restore(): Promise<void> {
  try {
    const [p, cur] = await Promise.all([presence(), currentHelp()])
    online.value = p.online
    active.value = cur
    liveDistance.value = null
    if (online.value || active.value) {
      startSocket()
    }
    if (active.value) {
      startSharing()
    } else if (online.value) {
      startHeartbeat()
    }
  } catch (e) {
    note.value = errorMessage(e, '读取状态失败')
  }
}

function goApply(): void {
  uni.redirectTo({ url: '/pages/volunteer/apply' })
}

function stopAll(): void {
  stopSpeaking()
  stopHeartbeat()
  stopSharing()
  unsubscribe?.()
  unsubscribe = null
  socket.close()
}

// ---------------------------------------------------------------- 上下线

async function toggleOnline(): Promise<void> {
  busy.value = true
  try {
    if (online.value) {
      await goOffline()
      online.value = false
      incoming.value = []
      stopHeartbeat()
      if (!active.value) {
        socket.close()
      }
      note.value = '已下线'
    } else {
      const agreed = await ensureConsent('HELP')
      if (!agreed) {
        note.value = '未同意“求助与位置共享”，不能上线接单'
        return
      }
      const fix = await locateOnce()
      const ok = await callWithHelpConsent(() => goOnline(fix))
      if (ok === null) {
        note.value = '未同意“求助与位置共享”，不能上线接单'
        return
      }
      online.value = true
      note.value = '已上线：附近有求助会提醒你，请保持本页在前台'
      startSocket()
      startHeartbeat()
      await poll(fix, true)
    }
  } catch (e) {
    toast.error(e instanceof Error && !('code' in e) ? e.message : errorMessage(e))
  } finally {
    busy.value = false
  }
}

function startHeartbeat(): void {
  stopHeartbeat()
  beats = 0
  heartbeatTimer = setInterval(() => void heartbeat(), HEARTBEAT_MS)
}

function stopHeartbeat(): void {
  if (heartbeatTimer) {
    clearInterval(heartbeatTimer)
    heartbeatTimer = null
  }
}

async function callWithHelpConsent<T>(task: () => Promise<T>): Promise<T | null> {
  try {
    return await task()
  } catch (e) {
    if (isConsentError(e, 'HELP')) {
      const agreed = await ensureConsent('HELP', true)
      if (!agreed) {
        return null
      }
      return await task()
    }
    throw e
  }
}

async function heartbeat(): Promise<void> {
  try {
    const fix = await locateOnce()
    await goOnline(fix)
    beats++
    // 推送断开时每次心跳都轮询；连着时每 30 秒对一次账
    if (!connected.value || beats % POLL_EVERY === 0) {
      await poll(fix, false)
    }
  } catch (e) {
    if (isConsentError(e, 'HELP')) {
      invalidateConsentCache()
      online.value = false
      incoming.value = []
      stopHeartbeat()
      if (!active.value) {
        socket.close()
      }
      note.value = '未同意“求助与位置共享”，已停止在线接单'
      return
    }
    note.value = e instanceof Error ? e.message : '心跳失败'
  }
}

async function poll(fix: Fix, allowPrompt = false): Promise<void> {
  if (allowPrompt) {
    const agreed = await ensureConsent('HELP')
    if (!agreed) {
      return
    }
  }
  const list = allowPrompt ? await callWithHelpConsent(() => nearbyHelps(fix)) : await nearbyHelps(fix)
  if (list === null) {
    return
  }
  incoming.value = list.map((h) => ({ id: h.id, needLabel: h.needLabel, note: h.note, distanceM: h.distanceM }))
}

// ---------------------------------------------------------------- 推送

function startSocket(): void {
  socket.onStateChange = (c) => {
    connected.value = c
  }
  if (!unsubscribe) {
    unsubscribe = socket.subscribe(onPush)
  }
  socket.open()
}

function onPush(m: PushMessage): void {
  const p = m.payload
  const helpId = Number(p.helpId)
  switch (m.type) {
    case 'HELP_NEW': {
      const item: Incoming = {
        id: helpId,
        needLabel: String(p.needLabel ?? '求助'),
        note: (p.note as string | null) ?? null,
        distanceM: Number(p.distanceM ?? 0),
      }
      incoming.value = [item, ...incoming.value.filter((x) => x.id !== helpId)]
      uni.vibrateLong({})
      toast.show(`附近 ${Math.round(item.distanceM)} 米有人需要帮忙：${item.needLabel}`)
      announce(`附近 ${Math.round(item.distanceM)} 米有人需要帮忙：${item.needLabel}${item.note ? `，${item.note}` : ''}`)
      break
    }
    case 'HELP_ACCEPTED':
      if (p.takenByOther) {
        incoming.value = incoming.value.filter((x) => x.id !== helpId)
      }
      break
    case 'HELP_CANCELLED':
      incoming.value = incoming.value.filter((x) => x.id !== helpId)
      if (active.value?.id === helpId) {
        endActive('求助者已取消')
      }
      break
    case 'HELP_FINISHED':
      if (active.value?.id === helpId) {
        endActive('求助者已结束服务，感谢你的帮助')
      }
      break
    case 'LOC_UPDATE':
      if (active.value?.id === helpId && p.from === 'REQUESTER' && p.distanceM !== null) {
        liveDistance.value = Number(p.distanceM)
      }
      break
    case 'HELP_ARRIVED':
      if (active.value?.id === helpId) {
        active.value = { ...active.value, status: 'IN_SERVICE' }
        uni.vibrateShort({})
        announce('已到达求助者身边')
      }
      break
    default:
      break
  }
}

// ---------------------------------------------------------------- 接单与服务

async function accept(item: Incoming): Promise<void> {
  busy.value = true
  try {
    const agreed = await ensureConsent('HELP')
    if (!agreed) {
      note.value = '未同意“求助与位置共享”，不能接单'
      return
    }
    const accepted = await callWithHelpConsent(() => acceptHelp(item.id))
    if (accepted === null) {
      note.value = '未同意“求助与位置共享”，不能接单'
      return
    }
    active.value = accepted
    liveDistance.value = null
    incoming.value = incoming.value.filter((x) => x.id !== item.id)
    stopHeartbeat()
    startSharing()
    note.value = '已接单：请尽快前往，位置每 5 秒共享一次'
  } catch (e) {
    toast.error(errorMessage(e, '接单失败'))
    incoming.value = incoming.value.filter((x) => x.id !== item.id)
  } finally {
    busy.value = false
  }
}

function startSharing(): void {
  stopSharing()
  void share()
  shareTimer = setInterval(() => void share(), SHARE_MS)
}

function stopSharing(): void {
  if (shareTimer) {
    clearInterval(shareTimer)
    shareTimer = null
  }
}

async function share(): Promise<void> {
  const help = active.value
  if (!help) {
    return
  }
  try {
    const fix = await locateOnce()
    const view = await shareLocation(help.id, fix)
    if (active.value?.id === view.id) {
      active.value = view
      if (view.distanceM !== null) {
        liveDistance.value = view.distanceM
      }
    }
  } catch (e) {
    note.value = errorMessage(e, '位置共享失败')
  }
}

async function arrive(): Promise<void> {
  if (!active.value) return
  await run(async (id) => {
    active.value = await arriveHelp(id)
  })
}

async function finish(): Promise<void> {
  if (!active.value) return
  await run(async (id) => {
    await finishHelp(id)
    endActive('服务已结束，感谢你的帮助')
  })
}

function cancel(): void {
  const help = active.value
  if (!help) return
  uni.showModal({
    title: '取消这次帮助？',
    content: '求助者会收到通知，需要重新发起求助',
    success: (res) => {
      if (res.confirm) {
        void run(async (id) => {
          await cancelHelp(id)
          endActive('已取消')
        })
      }
    },
  })
}

async function run(task: (id: number) => Promise<void>): Promise<void> {
  const help = active.value
  if (!help) return
  busy.value = true
  try {
    await task(help.id)
  } catch (e) {
    toast.error(errorMessage(e))
  } finally {
    busy.value = false
  }
}

function endActive(message: string): void {
  active.value = null
  liveDistance.value = null
  stopSharing()
  note.value = message
  announce(message)
  if (online.value) {
    startHeartbeat()
  } else {
    socket.close()
  }
}
</script>

<template>
  <view class="page">
    <wd-toast />
    <ConsentDialog />
    <view v-if="!isVolunteer" class="card">
      <text class="title">志愿者模式</text>
      <text class="muted">只有志愿者账号能使用。公众账号可以先申请，平台运营审核通过后就能上线接单。</text>
      <button class="btn primary" @click="goApply">申请成为志愿者</button>
    </view>

    <template v-else>
      <view class="card status" :class="{ on: online }">
        <text class="title">{{ online ? '在线中' : '已下线' }}</text>
        <text class="muted">
          {{ online ? (connected ? '推送已连接，附近有求助会马上提醒' : '推送正在重连，暂时靠定时刷新附近求助') : '上线后附近有人求助会提醒你' }}
        </text>
        <view v-if="canSpeak" class="speech-row">
          <text class="muted speech-text">语音提醒：有新求助、取消或到达时念出来</text>
          <wd-switch v-model="speechOn" aria-label="语音提醒" @change="onSwitch" />
        </view>
      </view>

      <view v-if="active" class="card active" aria-live="polite">
        <text class="label">正在帮助</text>
        <text class="title">{{ active.needLabel }} · {{ active.requesterName }}</text>
        <text class="state">{{ STATUS_TEXT[active.status] ?? active.status }}</text>
        <text class="distance">{{ distanceText }}</text>
        <text v-if="active.note" class="muted">说明：{{ active.note }}</text>
        <view class="actions">
          <button v-if="active.status === 'MATCHED'" class="btn primary" :disabled="busy" @click="arrive">已到达</button>
          <button class="btn primary" :disabled="busy" @click="finish">结束服务</button>
          <button v-if="active.status === 'MATCHED'" class="btn" :disabled="busy" @click="cancel">取消</button>
        </view>
      </view>

      <button v-if="!active" class="big-action" :class="{ off: online }" :disabled="busy" @click="toggleOnline">
        {{ online ? '下线' : '上线接单' }}
      </button>

      <view v-if="online && !active" class="list">
        <text class="section">附近的求助</text>
        <text v-if="incoming.length === 0" class="muted">暂时没有，有新的求助会提醒你。</text>
        <view v-for="h in incoming" :key="h.id" class="card incoming">
          <view class="row">
            <text class="title">{{ h.needLabel }}</text>
            <text class="distance">{{ Math.round(h.distanceM) }} 米</text>
          </view>
          <text v-if="h.note" class="muted">说明：{{ h.note }}</text>
          <button class="btn primary" :disabled="busy" @click="accept(h)">接单</button>
        </view>
      </view>

      <text v-if="note" class="note">{{ note }}</text>
      <text class="foot">在线期间请保持本页在前台：切到后台推送会断开，60 秒没有位置心跳就会自动下线。</text>
    </template>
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
  gap: 6px;
  padding: 16px;
  background: #fff;
  border-radius: 12px;
}

.status.on {
  border-left: 6px solid #1baf7a;
}

.speech-row {
  display: flex;
  gap: 12px;
  align-items: center;
  justify-content: space-between;
  margin-top: 4px;
}

.speech-text {
  flex: 1;
}

.active {
  border-left: 6px solid #2a78d6;
}

.title {
  font-size: 20px;
  font-weight: 600;
  color: #0b0b0b;
}

.label,
.section {
  font-size: 14px;
  color: #52514e;
}

.state {
  font-size: 18px;
  color: #0b0b0b;
}

.distance {
  font-size: 18px;
  font-weight: 600;
  color: #1c5cab;
}

.muted {
  font-size: 14px;
  color: #52514e;
}

.row {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.actions {
  display: flex;
  gap: 8px;
  margin-top: 8px;
}

.btn {
  flex: 1;
  width: 100%;
  height: 48px;
  line-height: 48px;
  font-size: 17px;
  border-radius: 10px;
  background: #f2f3f5;
  color: #0b0b0b;
}

.btn.primary {
  background: #1c5cab;
  color: #fff;
}

.big-action {
  width: 100%;
  height: 96px;
  line-height: 96px;
  font-size: 28px;
  font-weight: 600;
  border-radius: 16px;
  background: #1c5cab;
  color: #fff;
}

.big-action.off {
  background: #52514e;
}

.list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.note {
  font-size: 15px;
  color: #0b0b0b;
}

.foot {
  font-size: 12px;
  color: #898781;
}
</style>
