<script setup lang="ts">
import { onShow } from '@dcloudio/uni-app'
import { computed, ref } from 'vue'
import { useToast } from 'wot-design-uni'
import { fetchMe } from '../../api'
import { errorMessage } from '../../api/http'
import type { ApplicationView, NeedType, UserView } from '../../api/types'
import { applyVolunteer, myApplication } from '../../api/volunteer'
import { formatTime } from '../../utils/format'
import { NEED_TYPES } from '../../utils/labels'
import { getUser, requireLogin, saveUser } from '../../utils/session'

/*
 * 成为志愿者（FR-W10 的申请端）：公众账号选擅长的求助类型、写一句自我介绍，提交后由平台运营在管理端审核。
 * 审核中可以修改；被驳回能看到原因并重新申请；通过后账号就是志愿者，不用重新登录。
 * 只收这两项，不收身份证号、手机号。
 */
const toast = useToast()
const user = ref<UserView | null>(null)
const app = ref<ApplicationView | null>(null)
const loaded = ref(false)
const loadError = ref('')
const skills = ref<NeedType[]>([])
const intro = ref('')
const submitting = ref(false)

const isVolunteer = computed(() => user.value?.role === 'VOLUNTEER')
/** 只有公众账号能申请；求助者、管理端账号不能。 */
const canApply = computed(() => user.value?.role === 'PUBLIC')
/** 没申请过、审核中、被驳回时显示表单。 */
const showForm = computed(
  () => canApply.value && (app.value === null || app.value.status === 'PENDING' || app.value.status === 'REJECTED'),
)
const submitText = computed(() => {
  if (app.value?.status === 'PENDING') return '保存修改'
  if (app.value?.status === 'REJECTED') return '重新申请'
  return '提交申请'
})

onShow(() => {
  if (requireLogin()) {
    user.value = getUser()
    void load()
  }
})

async function load(): Promise<void> {
  try {
    const [me, mine] = await Promise.all([fetchMe(), myApplication()])
    saveUser(me)
    user.value = me
    app.value = mine
    skills.value = mine ? [...mine.skills] : []
    intro.value = mine?.intro ?? ''
    loadError.value = ''
  } catch (e) {
    loadError.value = errorMessage(e, '读取申请失败，请稍后再试')
  } finally {
    loaded.value = true
  }
}

async function onSubmit(): Promise<void> {
  if (skills.value.length === 0) {
    toast.warning('至少选一项擅长的求助类型')
    return
  }
  // 提交后状态会变成审核中，提示语要按提交前的状态选
  const editing = app.value?.status === 'PENDING'
  submitting.value = true
  try {
    app.value = await applyVolunteer(skills.value, intro.value)
    toast.success(editing ? '已保存' : '已提交，等平台运营审核')
  } catch (e) {
    toast.error(errorMessage(e, '提交失败，请稍后再试'))
  } finally {
    submitting.value = false
  }
}

function goVolunteer(): void {
  uni.redirectTo({ url: '/pages/volunteer/home' })
}
</script>

<template>
  <view class="page">
    <wd-toast />

    <view v-if="loadError" class="card warn-card" role="alert">
      <text>{{ loadError }}</text>
      <wd-button size="small" plain @click="load">重试</wd-button>
    </view>

    <template v-else-if="loaded">
      <!-- 已经是志愿者 -->
      <view v-if="isVolunteer" class="card ok-card">
        <text class="title">你已经是志愿者</text>
        <text class="muted">上线后附近有人求助会提醒你。</text>
        <wd-button type="primary" size="large" block @click="goVolunteer">进入志愿者模式</wd-button>
      </view>

      <!-- 被停用 -->
      <view v-else-if="app?.status === 'SUSPENDED'" class="card warn-card">
        <text class="title">志愿者资格已停用</text>
        <text v-if="app.reviewComment" class="muted">原因：{{ app.reviewComment }}</text>
        <text class="muted">如有疑问请联系平台运营。</text>
      </view>

      <!-- 求助者、管理端账号 -->
      <view v-else-if="!canApply" class="card">
        <text class="title">只有公众账号能申请</text>
        <text class="muted">当前账号不能申请成为志愿者。</text>
      </view>

      <template v-else>
        <view v-if="app?.status === 'PENDING'" class="card info-card" aria-live="polite">
          <text class="title">审核中</text>
          <text class="muted">{{ formatTime(app.appliedAt) }} 提交，平台运营会尽快处理。审核前可以修改。</text>
        </view>
        <view v-else-if="app?.status === 'REJECTED'" class="card warn-card" aria-live="polite">
          <text class="title">上次申请没有通过</text>
          <text v-if="app.reviewComment" class="muted">原因：{{ app.reviewComment }}</text>
          <text class="muted">按原因修改后可以重新申请。</text>
        </view>
        <view v-else class="card intro-card">
          <text class="title">帮附近的人一把</text>
          <text class="muted">视障、轮椅用户在附近求助时，你会收到提醒，就近帮忙过街、找出入口或搬抬。</text>
        </view>
      </template>

      <view v-if="showForm" class="card form">
        <text class="label">擅长的求助类型（可多选）</text>
        <wd-checkbox-group v-model="skills" shape="button" inline>
          <wd-checkbox v-for="t in NEED_TYPES" :key="t.value" :model-value="t.value">{{ t.label }}</wd-checkbox>
        </wd-checkbox-group>
        <text class="label">自我介绍（可选）</text>
        <wd-textarea
          v-model="intro"
          :maxlength="200"
          show-word-limit
          placeholder="比如：周末和工作日晚上有空，熟悉附近的地铁站"
        />
        <wd-button type="primary" size="large" block :loading="submitting" @click="onSubmit">{{ submitText }}</wd-button>
        <text class="foot">只收擅长的类型和自我介绍，不收身份证号、手机号。通过后只有你在志愿者模式里上线时才会共享位置。</text>
      </view>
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
  gap: 8px;
  padding: 16px;
  background: #fff;
  border-radius: 12px;
}

.ok-card {
  border-left: 6px solid #1baf7a;
}

.info-card,
.intro-card {
  border-left: 6px solid #2a78d6;
}

.warn-card {
  border-left: 6px solid #c98500;
}

.title {
  font-size: 20px;
  font-weight: 600;
  color: #0b0b0b;
}

.label {
  font-size: 15px;
  font-weight: 600;
  color: #0b0b0b;
}

.muted {
  font-size: 14px;
  color: #52514e;
}

.foot {
  font-size: 12px;
  color: #6b6a66;
}
</style>
