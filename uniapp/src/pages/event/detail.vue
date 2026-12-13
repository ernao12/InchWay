<script setup lang="ts">
import { onLoad, onShow } from '@dcloudio/uni-app'
import { computed, ref } from 'vue'
import { getEvent, sendFeedback } from '../../api/event'
import { ApiError, errorMessage } from '../../api/http'
import type { EventDetail, EventStatus, FeedbackResult } from '../../api/types'
import RouteMap, { type MapPoint } from '../../components/RouteMap.vue'
import { formatPercent, formatTime } from '../../utils/format'
import { CATEGORY_LABEL, EVENT_STATUS, severityColor, severityText } from '../../utils/labels'
import { locateGcj } from '../../utils/location'
import { requireLogin } from '../../utils/session'

// 事件详情 + “还在吗？”（FR-U06 ★）：确认或否认作为融合证据，可信度变化当场告诉用户
const eventId = ref(0)
const ev = ref<EventDetail | null>(null)
const loadError = ref('')
const sending = ref<'yes' | 'no' | null>(null)
const result = ref<FeedbackResult | null>(null)
const feedbackError = ref('')

onLoad((query) => {
  eventId.value = Number(query?.id ?? 0)
})

onShow(() => {
  if (requireLogin()) load()
})

async function load(): Promise<void> {
  if (!eventId.value) {
    loadError.value = '没有指定事件'
    return
  }
  try {
    ev.value = await getEvent(eventId.value)
    loadError.value = ''
  } catch (e) {
    loadError.value = errorMessage(e, '读取事件失败，请稍后再试')
  }
}

const live = computed(() => ev.value?.status === 'PENDING' || ev.value?.status === 'ACTIVE')
/** 提交中或冷却中：两个按钮都不能点 */
const blocked = computed(() => sending.value !== null || !!ev.value?.nextFeedbackAt)

const mapPoints = computed<MapPoint[]>(() => {
  const e = ev.value
  if (!e) return []
  const pending = e.status === 'PENDING'
  return [{
    id: e.id, lng: e.lng, lat: e.lat, kind: pending ? 'pending' : 'active', severity: e.severity,
    label: `${e.typeName}${pending ? '（待确认）' : ''}`,
  }]
})

const focusBox = computed(() => {
  const e = ev.value
  return e ? [e.lng - 0.0012, e.lat - 0.0009, e.lng + 0.0012, e.lat + 0.0009] : null
})

/** 冷却中：“你 18:02 说过还在，10 分钟内不用重复反馈”。 */
const cooldownText = computed(() => {
  const e = ev.value
  if (!e?.nextFeedbackAt || !e.myFeedback) return ''
  return `你 ${formatTime(e.myFeedback.at)} 说过“${e.myFeedback.stillThere ? '还在' : '没了'}”，${formatTime(e.nextFeedbackAt).slice(6)} 以后可以再反馈`
})

const ENDED_TEXT: Partial<Record<EventStatus, string>> = {
  EXPIRED: '这处障碍已经失效：很久没有人确认，或者大家都说没了。',
  REJECTED: '这条障碍信息没有通过审核。',
  RESOLVED: '这处障碍已经整改完成。',
}

const resultText = computed(() => {
  const r = result.value
  if (!r) return ''
  const before = formatPercent(r.credibilityBefore)
  const after = formatPercent(r.credibility)
  const change = before === after ? '这次没有改变可信度，已记录' : `可信度 ${before} → ${after}`
  let status = ''
  if (r.statusBefore !== r.status) {
    if (r.status === 'ACTIVE') status = '。已确认生效，路线会帮轮椅和视障用户绕开它'
    else if (r.status === 'PENDING') status = '。可信度下降，改为待确认'
    else if (r.status === 'EXPIRED') status = '。已失效，地图上不再显示'
  }
  return `谢谢反馈！${change}${status}`
})

async function send(stillThere: boolean): Promise<void> {
  sending.value = stillThere ? 'yes' : 'no'
  feedbackError.value = ''
  result.value = null
  try {
    const at = await locateGcj()
    result.value = await sendFeedback(eventId.value, stillThere, at)
    uni.vibrateShort({ fail: () => undefined })
    await load()
  } catch (e) {
    // 定位失败是普通 Error，接口错误（离得太远、刚反馈过）用后端给的说明
    feedbackError.value = e instanceof ApiError ? e.message : e instanceof Error ? e.message : '反馈失败，请稍后再试'
  } finally {
    sending.value = null
  }
}
</script>

<template>
  <view class="page">
    <view v-if="loadError" class="card" role="alert">
      <text class="error">{{ loadError }}</text>
    </view>

    <template v-if="ev">
      <view class="card">
        <text class="title" role="heading">{{ ev.typeName }}</text>
        <view class="tags">
          <text class="tag" :class="{ pending: ev.status === 'PENDING', ended: !live }">{{ EVENT_STATUS[ev.status] ?? ev.status }}</text>
          <text class="tag" :style="{ borderColor: severityColor(ev.severity) }">{{ severityText(ev.severity) }}</text>
          <text class="tag">{{ CATEGORY_LABEL[ev.category] ?? ev.category }}</text>
        </view>
        <text class="line">可信度 {{ formatPercent(ev.credibility) }}：{{ ev.reporterCount }} 人上报，{{ ev.confirmCount }} 次确认还在，{{ ev.denyCount }} 次说没了</text>
        <text class="line muted">首次发现 {{ formatTime(ev.firstSeenAt) }}；最近更新 {{ formatTime(ev.lastEvidenceAt) }}</text>
        <text v-if="ev.expectedEndAt" class="line muted">预计结束 {{ formatTime(ev.expectedEndAt) }}</text>
        <text v-if="ev.recurrenceCount >= 2" class="line warn-text">这个位置反复出现（第 {{ ev.recurrenceCount + 1 }} 次）</text>
      </view>

      <RouteMap :points="mapPoints" :focus-box="focusBox" :aria-label="`${ev.typeName}的位置地图`" />

      <view v-if="live" class="card ask">
        <text class="title" role="heading">它还在吗？</text>
        <text class="muted">路过时告诉我们：确认的多，路线就会绕开它；说没了的多，它会更快从地图上消失。</text>
        <view class="answers">
          <!-- H5 的 button 渲染成没有角色的 uni-button：补 role 和 aria-disabled，读屏才会说“按钮”“不可用” -->
          <button class="answer yes" hover-class="answer--pressed" role="button" :disabled="blocked" :aria-disabled="blocked"
                  :aria-label="sending === 'yes' ? '正在提交：还在' : '还在'" @click="send(true)">
            {{ sending === 'yes' ? '提交中…' : '还在' }}
          </button>
          <button class="answer no" hover-class="answer--pressed" role="button" :disabled="blocked" :aria-disabled="blocked"
                  :aria-label="sending === 'no' ? '正在提交：没了' : '没了'" @click="send(false)">
            {{ sending === 'no' ? '提交中…' : '没了' }}
          </button>
        </view>
        <text v-if="cooldownText" class="muted">{{ cooldownText }}</text>
        <text class="hint">要在障碍 {{ Math.round(ev.feedbackRadiusM) }} 米以内才能反馈；提交时取一次你的位置，只用来核对距离，不保存。</text>
      </view>
      <view v-else class="card">
        <text class="line">{{ ENDED_TEXT[ev.status] ?? '这处障碍已经结束。' }}不需要再反馈。</text>
      </view>

      <view v-if="result" class="card done" role="status" aria-live="polite">
        <text class="line">{{ resultText }}</text>
      </view>
      <view v-if="feedbackError" class="card" role="alert">
        <text class="error">{{ feedbackError }}</text>
      </view>
    </template>
  </view>
</template>

<style lang="scss" scoped>
.page {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 16px;
}

.card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 16px;
  border-radius: 12px;
  background: #fff;
}

.title {
  font-size: 20px;
  font-weight: 600;
}

.tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.tag {
  padding: 2px 10px;
  border: 2px solid #1c5cab;
  border-radius: 12px;
  font-size: 14px;
}

.tag.pending {
  border-style: dashed;
}

.tag.ended {
  border-color: #8f959e;
  color: #5c6370;
}

.line {
  font-size: 15px;
  line-height: 1.5;
}

.muted {
  color: #5c6370;
  font-size: 14px;
}

.warn-text {
  color: #9a4b00;
}

.error {
  color: #b4231e;
  font-size: 15px;
}

.answers {
  display: flex;
  gap: 12px;
}

/* 两个大按钮：触控区域足够大，文字本身就是结论 */
.answer {
  flex: 1;
  height: 72px;
  margin: 0;
  border-radius: 12px;
  font-size: 22px;
  font-weight: 600;
  line-height: 72px;
}

.answer::after {
  border: none;
}

.answer.yes {
  background: #1f6feb;
  color: #fff;
}

.answer.no {
  border: 2px solid #1f6feb;
  background: #fff;
  color: #1f6feb;
}

.answer--pressed {
  opacity: 0.85;
}

.answer[disabled] {
  opacity: 0.5;
}

.hint {
  color: #5c6370;
  font-size: 13px;
}

.done {
  border-left: 4px solid #1baf7a;
}
</style>
