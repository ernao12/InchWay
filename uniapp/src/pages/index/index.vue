<script setup lang="ts">
import { onShow } from '@dcloudio/uni-app'
import { ref } from 'vue'
import { fetchMe, logout } from '../../api'
import type { UserView } from '../../api/types'
import { clearSession, getUser, requireLogin, saveUser } from '../../utils/session'

// 规划 §7.4 的首页是“附近障碍地图 + 随手拍大按钮”；地图要等高德 / 腾讯地图的 Key，W2 先做入口
const user = ref<UserView | null>(null)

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
  }
})

function goCreate(): void {
  uni.navigateTo({ url: '/pages/report/create' })
}

function goMine(): void {
  uni.navigateTo({ url: '/pages/report/mine' })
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
    <wd-cell-group border>
      <wd-cell v-if="user?.role === 'VOLUNTEER'" title="志愿者模式" label="上线后接收附近的求助" is-link @click="goVolunteer" />
      <wd-cell v-if="user?.role === 'PUBLIC'" title="成为志愿者" label="帮附近的视障、轮椅用户过街、找出入口" is-link @click="goApply" />
      <wd-cell title="无障碍路线" label="按轮椅、婴儿车、视障等出行方式绕开障碍；去地铁站时推荐出入口" is-link @click="goRoute" />
      <wd-cell title="我的上报" is-link @click="goMine" />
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
</style>
