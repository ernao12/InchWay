<script setup lang="ts">
import { onShow } from '@dcloudio/uni-app'
import { ref } from 'vue'
import { useToast } from 'wot-design-uni'
import { CONSENT_POLICY_VERSION, fetchConsents, grantConsent, revokeConsent } from '../../api/consent'
import { errorMessage } from '../../api/http'
import type { ConsentView } from '../../api/types'
import { resetSensitiveProfileStorage, setCachedConsent, setCachedConsents } from '../../utils/consent'
import { formatTime } from '../../utils/format'
import { requireLogin } from '../../utils/session'

const toast = useToast()
const items = ref<ConsentView[]>([])
const loading = ref(false)
const busyScope = ref<string | null>(null)
const errorText = ref('')

onShow(() => {
  if (!requireLogin()) {
    return
  }
  void load()
})

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    const list = await fetchConsents()
    items.value = list
    setCachedConsents(list)
  } catch (e) {
    errorText.value = errorMessage(e, '读取隐私授权状态失败，请稍后再试')
  } finally {
    loading.value = false
  }
}

function statusLabel(item: ConsentView): string {
  if (item.granted) {
    return '已同意'
  }
  return item.revokedAt ? '已撤回' : '未同意'
}

function timeLabel(item: ConsentView): string {
  if (item.granted) {
    return `同意时间：${formatTime(item.grantedAt)}`
  }
  if (item.revokedAt) {
    return `撤回时间：${formatTime(item.revokedAt)}`
  }
  return '尚未同意'
}

async function onGrant(item: ConsentView): Promise<void> {
  if (busyScope.value) {
    return
  }
  busyScope.value = item.scope
  errorText.value = ''
  try {
    const updated = await grantConsent(item.scope, CONSENT_POLICY_VERSION)
    applyUpdated(updated)
    toast.success(`已同意“${item.title}”`)
  } catch (e) {
    const msg = errorMessage(e, '提交同意失败，请稍后再试')
    errorText.value = msg
    toast.error(msg)
  } finally {
    busyScope.value = null
  }
}

function onRevoke(item: ConsentView): void {
  if (busyScope.value) {
    return
  }
  uni.showModal({
    title: `撤回“${item.title}”？`,
    content: item.revokeEffect,
    confirmText: '确认撤回',
    cancelText: '取消',
    success: (res) => {
      if (res.confirm) {
        void doRevoke(item)
      }
    },
  })
}

async function doRevoke(item: ConsentView): Promise<void> {
  busyScope.value = item.scope
  errorText.value = ''
  try {
    const updated = await revokeConsent(item.scope)
    applyUpdated(updated)
    if (item.scope === 'PROFILE') {
      resetSensitiveProfileStorage()
    }
    toast.show(`已撤回“${item.title}”`)
  } catch (e) {
    const msg = errorMessage(e, '撤回失败，请稍后再试')
    errorText.value = msg
    toast.error(msg)
  } finally {
    busyScope.value = null
  }
}

function applyUpdated(updated: ConsentView): void {
  items.value = items.value.map((x) => (x.scope === updated.scope ? updated : x))
  setCachedConsent(updated)
}
</script>

<template>
  <view class="page">
    <wd-toast />
    <text class="intro">
      残障状况、求助记录与位置共享属于敏感个人信息，均需单独同意，你可随时在此查看或撤回。
    </text>

    <view v-if="errorText" class="card warn" role="alert">
      <text class="error">{{ errorText }}</text>
    </view>

    <text v-if="loading && items.length === 0" class="muted">正在读取…</text>

    <view v-for="item in items" :key="item.scope" class="card">
      <view class="head">
        <text class="title">{{ item.title }}</text>
        <text class="badge" :class="{ on: item.granted }">{{ statusLabel(item) }}</text>
      </view>
      <text class="muted">{{ timeLabel(item) }}</text>

      <text class="label">用途</text>
      <text class="text">{{ item.purpose }}</text>

      <text class="label">涉及的信息</text>
      <view class="list" role="list">
        <text v-for="(d, idx) in item.dataItems" :key="idx" class="text" role="listitem">· {{ d }}</text>
      </view>

      <text class="label">撤回后果</text>
      <text class="muted">{{ item.revokeEffect }}</text>

      <view class="actions">
        <wd-button
          v-if="!item.granted"
          block
          :loading="busyScope === item.scope"
          :disabled="busyScope !== null && busyScope !== item.scope"
          @click="onGrant(item)"
        >
          同意
        </wd-button>
        <wd-button
          v-else
          type="error"
          plain
          block
          :loading="busyScope === item.scope"
          :disabled="busyScope !== null && busyScope !== item.scope"
          @click="onRevoke(item)"
        >
          撤回
        </wd-button>
      </view>
    </view>
  </view>
</template>

<style lang="scss" scoped>
.page {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 16px;
}

.intro {
  font-size: 14px;
  line-height: 1.6;
  color: #52514e;
}

.card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 16px;
  background: #fff;
  border-radius: 12px;
}

.warn {
  border-left: 6px solid #b4231e;
}

.error {
  font-size: 14px;
  color: #b4231e;
}

.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.title {
  font-size: 18px;
  font-weight: 600;
  color: #0b0b0b;
}

.badge {
  padding: 2px 10px;
  font-size: 13px;
  color: #52514e;
  background: #f0f1f3;
  border-radius: 999px;
}

.badge.on {
  color: #0b6e4f;
  background: #e6f4ee;
}

.label {
  margin-top: 4px;
  font-size: 14px;
  font-weight: 600;
  color: #1f2329;
}

.text {
  font-size: 14px;
  line-height: 1.55;
  color: #3a3f47;
}

.list {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.muted {
  font-size: 13px;
  line-height: 1.5;
  color: #52514e;
}

.actions {
  margin-top: 8px;
}
</style>
