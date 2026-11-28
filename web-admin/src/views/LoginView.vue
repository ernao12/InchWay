<script setup lang="ts">
import type { FormInstance, FormRules } from 'element-plus'
import { computed, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ApiError } from '../api/http'
import { useAuthStore } from '../stores/auth'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()

const formRef = ref<FormInstance>()
const form = reactive({ username: '', password: '' })
const rules: FormRules = {
  username: [{ required: true, message: '请输入用户名', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }],
}
const loading = ref(false)
const errorText = ref('')

const NOTICES: Record<string, string> = {
  expired: '登录已过期，请重新登录',
  forbidden: '这个账号没有管理端权限（公众和志愿者请使用小程序）',
  offline: '连不上后端服务，请确认它已启动',
}
const notice = computed(() => NOTICES[String(route.query.reason ?? '')] ?? '')

/** 只接受站内路径，避免登录后被带到别的网站。 */
function redirectTarget(): string {
  const r = route.query.redirect
  return typeof r === 'string' && r.startsWith('/') && !r.startsWith('//') ? r : '/map'
}

async function onSubmit(): Promise<void> {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) {
    return
  }
  loading.value = true
  errorText.value = ''
  try {
    await auth.login(form.username.trim(), form.password)
    if (!auth.isAdmin) {
      await auth.logout()
      errorText.value = NOTICES.forbidden ?? ''
      return
    }
    await router.replace(redirectTarget())
  } catch (e) {
    errorText.value = e instanceof ApiError ? e.message : '登录失败，请稍后再试'
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <main class="login-page">
    <section class="login-card" aria-labelledby="login-title">
      <h1 id="login-title">寸步无碍 · 管理端</h1>
      <p class="subtitle">城市微尺度无障碍障碍的众包感知与协同处置</p>
      <el-alert v-if="errorText" :title="errorText" type="error" show-icon :closable="false" role="alert" />
      <el-alert v-else-if="notice" :title="notice" type="warning" show-icon :closable="false" />
      <el-form ref="formRef" :model="form" :rules="rules" label-position="top" @submit.prevent="onSubmit">
        <el-form-item label="用户名" prop="username">
          <el-input v-model="form.username" autocomplete="username" maxlength="32" />
        </el-form-item>
        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            autocomplete="current-password"
            maxlength="72"
          />
        </el-form-item>
        <el-button type="primary" native-type="submit" :loading="loading" class="submit">登录</el-button>
      </el-form>
      <p class="hint">
        演示账号：admin（超级管理员）、operator（运营）、reviewer（审核员）、handler-city（处置单位），密码是
        deploy/.env 里的 DEMO_PASSWORD。
      </p>
    </section>
  </main>
</template>

<style scoped>
.login-page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  box-sizing: border-box;
}

.login-card {
  width: 380px;
  padding: 32px;
  background: #fff;
  border: 1px solid var(--iw-border);
  border-radius: 8px;
}

h1 {
  margin: 0;
  font-size: 22px;
}

.subtitle {
  margin: 8px 0 20px;
  color: var(--iw-muted);
  font-size: 14px;
}

.el-alert {
  margin-bottom: 16px;
}

.submit {
  width: 100%;
  margin-top: 4px;
}

.hint {
  margin: 20px 0 0;
  color: var(--iw-muted);
  font-size: 12px;
  line-height: 1.6;
}
</style>
