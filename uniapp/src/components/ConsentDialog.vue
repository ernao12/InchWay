<script setup lang="ts">
import { onUnmounted } from 'vue'
import { confirmConsentDialog, consentDialogState, declineConsentDialog } from '../utils/consent'

onUnmounted(() => {
  if (consentDialogState.visible) {
    declineConsentDialog()
  }
})
</script>

<template>
  <wd-popup
    v-model="consentDialogState.visible"
    position="center"
    :close-on-click-modal="false"
    custom-style="width: 88%; max-width: 420px; border-radius: 16px; overflow: hidden; background: #ffffff;"
  >
    <view v-if="consentDialogState.item" class="dialog" role="dialog" aria-modal="true">
      <text class="title" role="heading">{{ consentDialogState.item.title }}</text>
      <scroll-view scroll-y class="body">
        <text class="section-label">用途</text>
        <text class="para">{{ consentDialogState.item.purpose }}</text>

        <text class="section-label">涉及的敏感个人信息</text>
        <view class="items" role="list">
          <text v-for="(it, idx) in consentDialogState.item.dataItems" :key="idx" class="item" role="listitem">
            · {{ it }}
          </text>
        </view>

        <text class="section-label">撤回方式与后果</text>
        <text class="para">
          你随时可以在“首页 → 隐私与授权”中撤回这项同意。{{ consentDialogState.item.revokeEffect }}
        </text>
      </scroll-view>

      <text v-if="consentDialogState.error" class="error" role="alert">{{ consentDialogState.error }}</text>

      <!-- 两个按钮外观均不默认选中，由用户明确选择 -->
      <view class="actions">
        <button class="btn" :disabled="consentDialogState.submitting" @click="declineConsentDialog">
          不同意
        </button>
        <button class="btn" :disabled="consentDialogState.submitting" @click="confirmConsentDialog">
          {{ consentDialogState.submitting ? '提交中…' : '同意' }}
        </button>
      </view>
    </view>
  </wd-popup>
</template>

<style lang="scss" scoped>
.dialog {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 20px 18px 18px;
  background: #fff;
}

.title {
  font-size: 20px;
  font-weight: 600;
  color: #0b0b0b;
}

.body {
  max-height: 52vh;
}

.section-label {
  display: block;
  margin-top: 10px;
  margin-bottom: 4px;
  font-size: 14px;
  font-weight: 600;
  color: #1f2329;
}

.section-label:first-child {
  margin-top: 0;
}

.para {
  display: block;
  font-size: 14px;
  line-height: 1.6;
  color: #3a3f47;
}

.items {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.item {
  font-size: 14px;
  line-height: 1.55;
  color: #3a3f47;
}

.error {
  font-size: 14px;
  color: #b4231e;
}

.actions {
  display: flex;
  gap: 10px;
  margin-top: 4px;
}

.btn {
  flex: 1;
  height: 46px;
  margin: 0;
  padding: 0 12px;
  font-size: 16px;
  font-weight: 500;
  line-height: 44px;
  color: #0b0b0b;
  background: #f5f6f8;
  border: 1px solid #c9cdd4;
  border-radius: 10px;
}

.btn::after {
  border: none;
}
</style>
