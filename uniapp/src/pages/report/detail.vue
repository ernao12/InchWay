<script setup lang="ts">
import { onLoad, onPullDownRefresh, onShow } from '@dcloudio/uni-app'
import { computed, ref } from 'vue'
import { getReport, listObstacleTypes, reportTimeline } from '../../api'
import { errorMessage } from '../../api/http'
import type { ReportTimeline, ReportView } from '../../api/types'
import { formatTime } from '../../utils/format'
import { EVENT_STATUS, REPORT_STATUS } from '../../utils/labels'
import { requireLogin } from '../../utils/session'

// 上报进度（FR-U04）：状态时间线 + 这条上报帮助路线绕开障碍的次数。障碍本身的情况在 pages/event/detail
const reportId = ref(0)
const report = ref<ReportView | null>(null)
const timeline = ref<ReportTimeline | null>(null)
const typeNames = ref<Record<string, string>>({})
const loadError = ref('')

const STAGE_LABEL: Record<string, string> = {
  UPLOAD: '上传',
  AI: 'AI 初筛',
  SUBMIT: '提交',
  REVIEW: '人工复核',
  EVENT: '事件',
  ORDER: '整改工单',
}

onLoad((query) => {
  reportId.value = Number(query?.id ?? 0)
})

onShow(() => {
  if (requireLogin()) void load()
})

onPullDownRefresh(() => void load())

async function load(): Promise<void> {
  if (!reportId.value) {
    loadError.value = '没有指定上报'
    uni.stopPullDownRefresh()
    return
  }
  try {
    const [r, t] = await Promise.all([getReport(reportId.value, 'WGS84'), reportTimeline(reportId.value)])
    report.value = r
    timeline.value = t
    loadError.value = ''
    if (Object.keys(typeNames.value).length === 0) void loadTypes()
  } catch (e) {
    loadError.value = errorMessage(e, '读取上报失败，请下拉重试')
  } finally {
    uni.stopPullDownRefresh()
  }
}

async function loadTypes(): Promise<void> {
  try {
    const names: Record<string, string> = {}
    for (const t of await listObstacleTypes()) names[t.code] = t.name
    typeNames.value = names
  } catch {
    // 类型名只用于显示，失败时只显示编码
  }
}

const typeLabel = computed(() => {
  const r = report.value
  const code = r?.userTypeCode ?? r?.ai?.typeCode
  if (!code) return '未选择类型'
  const name = typeNames.value[code]
  return name ? `${code} ${name}` : code
})

const statusTag = computed(() => {
  const s = report.value?.status ?? ''
  return REPORT_STATUS[s] ?? { text: s, tag: 'default' as const }
})

/** 时间线只列已经发生的事；这里说明接下来在等什么，已经结束的不说。 */
const nextHint = computed(() => {
  const t = timeline.value
  if (!t) return ''
  switch (t.status) {
    case 'AI_PENDING':
      return 'AI 正在识别，通常几秒内完成。'
    case 'AI_DONE':
    case 'AI_FAILED':
      return '这条还是草稿，没有提交。'
    case 'IN_REVIEW':
      return '正在等审核员复核，通过后才会出现在地图上。'
    case 'REJECTED':
      return ''
  }
  switch (t.eventStatus) {
    case 'PENDING':
      return '正在等更多人确认；路过的人在“附近障碍”里点“还在”，它就会更快生效。'
    case 'ACTIVE':
      return '已经生效，规划路线时会绕开它；有整改工单时，处置进度会继续出现在这里。'
    default:
      return ''
  }
})

const eventEnded = computed(() => {
  const s = timeline.value?.eventStatus
  return s === 'EXPIRED' || s === 'REJECTED' || s === 'RESOLVED'
})

function openEvent(): void {
  const id = timeline.value?.eventId
  if (id) uni.navigateTo({ url: `/pages/event/detail?id=${id}` })
}
</script>

<template>
  <view class="page">
    <view v-if="loadError" class="card" role="alert">
      <text class="error">{{ loadError }}</text>
    </view>

    <template v-if="report && timeline">
      <view class="card head">
        <image v-if="report.photoUrl" class="photo" :src="report.photoUrl" mode="aspectFill" aria-label="上报的照片" />
        <view class="head-info">
          <text class="title" role="heading">{{ typeLabel }}</text>
          <view class="row">
            <wd-tag :type="statusTag.tag" plain>{{ statusTag.text }}</wd-tag>
            <text v-if="timeline.eventStatus" class="muted">事件{{ EVENT_STATUS[timeline.eventStatus] ?? timeline.eventStatus }}</text>
          </view>
          <text class="muted">{{ formatTime(report.createdAt) }}（北京时间）上传</text>
        </view>
      </view>

      <view v-if="timeline.eventId" class="card detour" role="status">
        <!-- 数字不单独套一层 text：读屏把整句当一个文本读，不会漏掉数字 -->
        <text v-if="timeline.detourCount > 0" class="detour-text detour-strong">这条上报已帮助 {{ timeline.detourCount }} 次路线绕开障碍</text>
        <text v-else class="detour-text">还没有路线因为它绕开障碍。</text>
        <text class="hint">别人规划路线时，本来要经过这里、因为这处障碍改了道，记一次；同一个人同一个小时内只记一次，你自己规划路线不算。</text>
      </view>

      <view v-if="nextHint" class="card next" role="status">
        <text class="line">{{ nextHint }}</text>
      </view>

      <view class="card">
        <text class="section" role="heading">进度</text>
        <view class="steps" role="list">
          <view v-for="(s, i) in timeline.steps" :key="i" class="step" role="listitem">
            <view class="rail">
              <view class="dot" :class="{ last: i === timeline.steps.length - 1 }" />
              <view v-if="i < timeline.steps.length - 1" class="bar" />
            </view>
            <view class="step-body">
              <view class="row">
                <text class="step-title">{{ s.title }}</text>
                <text class="stage">{{ STAGE_LABEL[s.stage] ?? s.stage }}</text>
              </view>
              <text v-if="s.detail" class="line">{{ s.detail }}</text>
              <text class="muted small">{{ s.at ? formatTime(s.at) : '时间未记录' }}</text>
            </view>
          </view>
        </view>
        <text class="hint">时间都是北京时间。审核员和处置人员是谁、写了什么说明，这里不显示。</text>
      </view>

      <view v-if="timeline.eventId" class="card">
        <wd-cell :title="eventEnded ? '查看这处障碍（已结束）' : '查看这处障碍，告诉大家它还在不在'" is-link @click="openEvent" />
      </view>
    </template>
  </view>
</template>

<style lang="scss" scoped>
.page {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 12px;
}

.card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 14px;
  border-radius: 12px;
  background: #fff;
}

.head {
  flex-direction: row;
  gap: 12px;
}

.photo {
  flex-shrink: 0;
  width: 96px;
  height: 96px;
  border-radius: 8px;
  background: #f0f1f3;
}

.head-info {
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  gap: 6px;
  min-width: 0;
}

.title {
  font-size: 18px;
  font-weight: 600;
}

.section {
  font-size: 17px;
  font-weight: 600;
}

.row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.detour {
  background: #e8f4ec;
}

.detour-text {
  color: #1f6b3a;
  font-size: 16px;
  line-height: 1.5;
}

.detour-strong {
  font-size: 17px;
  font-weight: 700;
}

.next {
  background: #eef3fb;
}

.steps {
  display: flex;
  flex-direction: column;
}

.step {
  display: flex;
  gap: 10px;
}

.rail {
  display: flex;
  flex-direction: column;
  align-items: center;
  width: 14px;
  padding-top: 5px;
}

.dot {
  width: 10px;
  height: 10px;
  border: 2px solid #1c5cab;
  border-radius: 50%;
  background: #fff;
}

.dot.last {
  background: #1c5cab;
}

.bar {
  flex: 1;
  width: 2px;
  min-height: 18px;
  background: #c9d6ea;
}

.step-body {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 2px;
  padding-bottom: 14px;
  min-width: 0;
}

.step-title {
  font-size: 15px;
  font-weight: 600;
}

.stage {
  padding: 0 6px;
  border: 1px solid #c9d6ea;
  border-radius: 8px;
  color: #1c5cab;
  font-size: 12px;
}

.line {
  font-size: 14px;
  line-height: 1.5;
}

.muted {
  color: #5c6370;
  font-size: 14px;
}

.small {
  font-size: 13px;
}

.hint {
  color: #5c6370;
  font-size: 13px;
  line-height: 1.5;
}

.error {
  color: #b4231e;
  font-size: 15px;
}
</style>
