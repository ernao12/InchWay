<script setup lang="ts">
import { DocumentChecked, MapLocation } from '@element-plus/icons-vue'
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '../stores/auth'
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
      <!-- 页面清单见规划 §7.3：复核工作台（W3）、工单（W4）、看板（W5）等随功能加入 -->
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
        <el-menu-item v-if="canReview" index="/review">
          <el-icon><DocumentChecked /></el-icon>
          <span>复核工作台</span>
        </el-menu-item>
      </el-menu>
    </el-aside>
    <el-container direction="vertical">
      <el-header class="header">
        <h1 class="title">{{ route.meta.title }}</h1>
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
