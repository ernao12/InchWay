<script setup lang="ts">
import { onLoad, onPullDownRefresh, onReachBottom } from '@dcloudio/uni-app'
import { computed, ref } from 'vue'
import { useToast } from 'wot-design-uni'
import { listObstacleTypes, myReports } from '../../api'
import { errorMessage } from '../../api/http'
import type { ReportView } from '../../api/types'
import { formatTime } from '../../utils/format'
import { REPORT_STATUS } from '../../utils/labels'
import { requireLogin } from '../../utils/session'

// 我的上报（FR-U04）。规划里的“状态时间线”“帮助了 N 次绕行”要等事件时间线和路由统计接口，之后再加
const PAGE_SIZE = 10

const toast = useToast()
const items = ref<ReportView[]>([])
const total = ref(0)
const page = ref(0)
const loading = ref(false)
const loaded = ref(false)
const typeNames = ref<Record<string, string>>({})

const hasMore = computed(() => items.value.length < total.value)

async function load(reset: boolean): Promise<void> {
  if (loading.value || (!reset && loaded.value && !hasMore.value)) {
    uni.stopPullDownRefresh()
    return
  }
  loading.value = true
  try {
    const next = reset ? 1 : page.value + 1
    const r = await myReports(next, PAGE_SIZE, 'WGS84')
    items.value = reset ? r.records : [...items.value, ...r.records]
    total.value = r.total
    page.value = next
    loaded.value = true
  } catch (e) {
    toast.error(errorMessage(e, '加载失败，请下拉重试'))
  } finally {
    loading.value = false
    uni.stopPullDownRefresh()
  }
}

async function loadTypes(): Promise<void> {
  try {
    const names: Record<string, string> = {}
    for (const t of await listObstacleTypes()) {
      names[t.code] = t.name
    }
    typeNames.value = names
  } catch {
    // 类型名只用于显示，失败时只显示编码
  }
}

function typeLabel(r: ReportView): string {
  const code = r.userTypeCode ?? r.ai?.typeCode
  if (!code) {
    return '未选择类型'
  }
  const name = typeNames.value[code]
  return name ? `${code} ${name}` : code
}

function statusOf(r: ReportView): { text: string; tag: 'primary' | 'success' | 'warning' | 'danger' | 'default' } {
  return REPORT_STATUS[r.status] ?? { text: r.status, tag: 'default' }
}

function goCreate(): void {
  uni.redirectTo({ url: '/pages/report/create' })
}

onLoad(() => {
  if (requireLogin()) {
    void loadTypes()
    void load(true)
  }
})
onPullDownRefresh(() => void load(true))
onReachBottom(() => void load(false))
</script>

<template>
  <view class="page">
    <wd-toast />
    <view v-for="r in items" :key="r.id" class="item">
      <image v-if="r.photoUrl" class="thumb" :src="r.photoUrl" mode="aspectFill" />
      <view v-else class="thumb thumb--empty"><text class="muted small">无照片</text></view>
      <view class="info">
        <text class="type">{{ typeLabel(r) }}</text>
        <view class="row">
          <wd-tag :type="statusOf(r).tag" plain>{{ statusOf(r).text }}</wd-tag>
          <text v-if="r.eventId" class="muted small">事件 #{{ r.eventId }}</text>
        </view>
        <text class="muted small">{{ formatTime(r.createdAt) }}（北京时间）</text>
      </view>
    </view>

    <view v-if="loading" class="footer"><wd-loading /></view>
    <view v-else-if="loaded && items.length === 0" class="empty">
      <text class="muted">还没有上报。</text>
      <wd-button type="primary" @click="goCreate">去随手拍</wd-button>
    </view>
    <view v-else-if="loaded && !hasMore" class="footer">
      <text class="muted small">共 {{ total }} 条，已经到底了</text>
    </view>
  </view>
</template>

<style lang="scss" scoped>
.page {
  padding: 12px;
}

.item {
  display: flex;
  gap: 12px;
  margin-bottom: 10px;
  padding: 12px;
  border-radius: 10px;
  background: #fff;
}

.thumb {
  flex-shrink: 0;
  width: 84px;
  height: 84px;
  border-radius: 6px;
  background: #f0f1f3;
}

.thumb--empty {
  display: flex;
  align-items: center;
  justify-content: center;
}

.info {
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  gap: 4px;
  min-width: 0;
}

.type {
  font-size: 16px;
  font-weight: 600;
}

.row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.muted {
  color: #5c6370;
}

.small {
  font-size: 13px;
}

.footer {
  display: flex;
  justify-content: center;
  padding: 12px 0 24px;
}

.empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  padding: 48px 0;
}
</style>
