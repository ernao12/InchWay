<script setup lang="ts">
import { Avatar, Connection, DataAnalysis, DocumentChecked, MapLocation, Tickets, User } from '@element-plus/icons-vue'
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useAuthStore } from '../stores/auth'
import { useDemoClockStore } from '../stores/demoClock'
import { REVIEW_ROLES, ROLE_LABEL } from '../utils/labels'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()

// 窄屏时侧栏只显示图标（悬停显示菜单名），给地图让出宽度
const narrowQuery = window.matchMedia('(max-width: 960px)')
const narrow = ref(narrowQuery.matches)
function onNarrowChange(e: MediaQueryListEvent): void {
  narrow.value = e.matches
}
onMounted(() => narrowQuery.addEventListener('change', onNarrowChange))
onBeforeUnmount(() => narrowQuery.removeEventListener('change', onNarrowChange))

const canReview = computed(() => auth.hasAnyRole(REVIEW_ROLES))

// 演示时钟（FR-W11）：启用后页头一直显示角标，让观众知道时间被加速了（规划 §7.1）
const demo = useDemoClockStore()
const canControlClock = computed(() => auth.hasAnyRole(['SUPER_ADMIN', 'OPERATOR']))
const canManage = computed(() => auth.hasAnyRole(['SUPER_ADMIN', 'OPERATOR']))
const demoFormat = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hourCycle: 'h23',
})
const demoTimeText = computed(() => (demo.now ? demoFormat.format(new Date(demo.now)) : ''))

async function changeClock(body: { speed?: number; advanceSeconds?: number; reset?: boolean }, done: string): Promise<void> {
  try {
    await demo.update(body)
    ElMessage.success(done)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}
onMounted(() => demo.start())
onBeforeUnmount(() => demo.stop())

const roleLabel = computed(() => {
  const role = auth.user?.role
  return role ? (ROLE_LABEL[role] ?? role) : ''
})

async function onLogout(): Promise<void> {
  await auth.logout()
  await router.push({ name: 'login' })
}
</script>

<template>
  <a class="skip-link" href="#main">跳到主要内容</a>
  <el-container class="layout">
    <el-aside :width="narrow ? '64px' : '208px'" class="aside">
      <div class="brand" :class="{ compact: narrow }">
        <template v-if="narrow">寸步</template>
        <template v-else>寸步无碍<span>管理端</span></template>
      </div>
      <!-- 页面清单见规划 §7.3：复核工作台（W3）、工单与统计看板（W4）等随功能加入 -->
      <el-menu
        :default-active="route.path"
        :collapse="narrow"
        :collapse-transition="false"
        router
        aria-label="主菜单"
      >
        <el-menu-item index="/map">
          <el-icon><MapLocation /></el-icon>
          <span>障碍事件地图</span>
        </el-menu-item>
        <el-menu-item index="/network">
          <el-icon><Connection /></el-icon>
          <span>试点路网</span>
        </el-menu-item>
        <el-menu-item index="/dashboard">
          <el-icon><DataAnalysis /></el-icon>
          <span>统计看板</span>
        </el-menu-item>
        <el-menu-item index="/work-orders">
          <el-icon><Tickets /></el-icon>
          <span>工单</span>
        </el-menu-item>
        <el-menu-item v-if="canReview" index="/review">
          <el-icon><DocumentChecked /></el-icon>
          <span>复核工作台</span>
        </el-menu-item>
        <el-menu-item v-if="canManage" index="/volunteers">
          <el-icon><Avatar /></el-icon>
          <span>志愿者审核</span>
        </el-menu-item>
        <el-menu-item v-if="canManage" index="/system/users">
          <el-icon><User /></el-icon>
          <span>用户与角色</span>
        </el-menu-item>
      </el-menu>
    </el-aside>
    <el-container direction="vertical">
      <el-header class="header">
        <h1 class="title">{{ route.meta.title }}</h1>
        <el-popover v-if="demo.enabled" placement="bottom-end" :width="320" trigger="click">
          <template #reference>
            <button type="button" class="demo-badge" :class="{ fast: demo.accelerated }">
              演示时钟 ×{{ demo.speed }} · {{ demoTimeText }}
            </button>
          </template>
          <div class="demo-panel">
            <p>演示时间 {{ demoTimeText }}（北京时间），倍速 ×{{ demo.speed }}</p>
            <template v-if="canControlClock">
              <div class="demo-row">
                <span>倍速</span>
                <el-button
                  v-for="s in [1, 60, 3600]"
                  :key="s"
                  size="small"
                  :type="demo.speed === s ? 'primary' : 'default'"
                  @click="changeClock({ speed: s }, `已切换到 ×${s}`)"
                >
                  ×{{ s }}
                </el-button>
              </div>
              <div class="demo-row">
                <span>向前跳</span>
                <el-button size="small" @click="changeClock({ advanceSeconds: 3600 }, '已向前跳 1 小时')">1 小时</el-button>
                <el-button size="small" @click="changeClock({ advanceSeconds: 86400 }, '已向前跳 1 天')">1 天</el-button>
              </div>
              <el-button size="small" plain @click="changeClock({ reset: true }, '已复位到真实时间')">复位到真实时间</el-button>
              <p class="demo-hint">复位后，加速期间产生的数据会落在“将来”，最好重新准备演示数据。</p>
            </template>
            <p v-else class="demo-hint">只有运营和超级管理员可以调整。</p>
          </div>
        </el-popover>
        <div class="user">
          <span>
            {{ auth.user?.displayName }}<small>（{{ roleLabel }}）</small>
          </span>
          <el-button text @click="onLogout">退出登录</el-button>
        </div>
      </el-header>
      <el-main id="main" class="main" tabindex="-1">
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<style scoped>
.layout {
  height: 100vh;
}

.aside {
  overflow-x: hidden;
  background: #fff;
  border-right: 1px solid var(--iw-border);
}

.brand {
  height: 56px;
  display: flex;
  align-items: baseline;
  gap: 6px;
  padding: 0 20px;
  font-size: 18px;
  font-weight: 600;
  line-height: 56px;
  border-bottom: 1px solid var(--iw-border);
}

.brand.compact {
  justify-content: center;
  padding: 0;
  font-size: 15px;
}

.brand span {
  font-size: 13px;
  font-weight: 400;
  color: var(--iw-muted);
}

.aside :deep(.el-menu) {
  border-right: none;
}

.header {
  height: 56px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  background: #fff;
  border-bottom: 1px solid var(--iw-border);
}

.title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
}

.demo-badge {
  margin-left: auto;
  margin-right: 16px;
  padding: 2px 10px;
  border: 1px solid #d9dce1;
  border-radius: 12px;
  background: #f5f6f8;
  color: var(--iw-text);
  font: inherit;
  font-size: 13px;
  cursor: pointer;
}

/* 加速时更醒目：浅黄底、深色字（对比度足够），提醒观众时间被加速了 */
.demo-badge.fast {
  border-color: #e0a100;
  background: #fff3d6;
  font-weight: 600;
}

.demo-panel p {
  margin: 0 0 8px;
  font-size: 13px;
}

.demo-row {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 8px;
  font-size: 13px;
}

.demo-row > span {
  width: 48px;
  color: var(--iw-muted);
}

.demo-hint {
  margin-top: 8px !important;
  color: var(--iw-muted);
  font-size: 12px !important;
}

.user {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 14px;
}

.user small {
  color: var(--iw-muted);
}

.main {
  padding: 16px;
  overflow: auto;
}

.main:focus {
  outline: none;
}
</style>
