<script setup lang="ts">
import { onLoad } from '@dcloudio/uni-app'
import { ref } from 'vue'
import { useToast } from 'wot-design-uni'
import { login } from '../../api'
import { errorMessage } from '../../api/http'
import { saveSession } from '../../utils/session'

const toast = useToast()
const username = ref('')
const password = ref('')
const loading = ref(false)
const notice = ref('')

onLoad((query) => {
  if (query?.reason === 'expired') {
    notice.value = '登录已过期，请重新登录'
  }
})

async function onSubmit(): Promise<void> {
  if (!username.value.trim() || !password.value) {
    toast.warning('请输入用户名和密码')
    return
  }
  loading.value = true
  try {
    const result = await login(username.value.trim(), password.value)
    saveSession(result.token, result.user)
    uni.reLaunch({ url: '/pages/index/index' })
  } catch (e) {
    toast.error(errorMessage(e, '登录失败，请稍后再试'))
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <view class="page">
    <wd-toast />
    <view class="hero">
      <text class="title">寸步无碍</text>
      <text class="subtitle">看到障碍，随手一拍，帮需要的人绕开它</text>
    </view>
    <view v-if="notice" class="notice">{{ notice }}</view>
    <wd-cell-group border>
      <wd-input v-model="username" label="用户名" label-width="72px" placeholder="例如 public1" clearable />
      <wd-input
        v-model="password"
        label="密码"
        label-width="72px"
        placeholder="请输入密码"
        show-password
        clearable
        @confirm="onSubmit"
      />
    </wd-cell-group>
    <view class="actions">
      <wd-button type="primary" size="large" block :loading="loading" @click="onSubmit">登录</wd-button>
    </view>
    <text class="hint">
      演示账号：public1、public2（公众），volunteer1（志愿者）。微信一键登录在拿到小程序 AppSecret 后接入。
    </text>
  </view>
</template>

<style lang="scss" scoped>
.page {
  padding: 48px 16px 24px;
}

.hero {
  display: flex;
  flex-direction: column;
  align-items: center;
  margin-bottom: 32px;
}

.title {
  font-size: 28px;
  font-weight: 600;
}

.subtitle {
  margin-top: 8px;
  color: #5c6370;
  font-size: 15px;
}

.notice {
  margin-bottom: 12px;
  padding: 10px 12px;
  border-radius: 6px;
  background: #fff7e6;
  color: #8a5a00;
  font-size: 14px;
}

.actions {
  margin-top: 24px;
}

.hint {
  display: block;
  margin-top: 20px;
  color: #5c6370;
  font-size: 13px;
}
</style>
