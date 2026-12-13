import { createRouter, createWebHistory } from 'vue-router'
import { ApiError, CODE_UNAUTHORIZED } from '../api/http'
import { useAuthStore } from '../stores/auth'
import { REVIEW_ROLES } from '../utils/labels'

// 页面清单见规划 §7.3；W2 先做登录和事件地图，其余页面随对应功能加入
export const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: '/login',
      name: 'login',
      component: () => import('../views/LoginView.vue'),
      meta: { public: true, title: '登录' },
    },
    {
      path: '/',
      component: () => import('../layouts/AdminLayout.vue'),
      children: [
        { path: '', redirect: '/map' },
        {
          path: 'map',
          name: 'map',
          component: () => import('../views/EventMapView.vue'),
          meta: { title: '障碍事件地图' },
        },
        {
          path: 'network',
          name: 'network',
          component: () => import('../views/NetworkView.vue'),
          meta: { title: '试点路网' },
        },
        {
          path: 'dashboard',
          name: 'dashboard',
          component: () => import('../views/DashboardView.vue'),
          meta: { title: '统计看板' },
        },
        {
          path: 'events/:id',
          name: 'event-detail',
          component: () => import('../views/EventDetailView.vue'),
          meta: { title: '事件详情' },
        },
        {
          path: 'work-orders',
          name: 'work-orders',
          component: () => import('../views/WorkOrderList.vue'),
          meta: { title: '工单' },
        },
        {
          path: 'work-orders/:id',
          name: 'work-order-detail',
          component: () => import('../views/WorkOrderDetailView.vue'),
          meta: { title: '工单详情' },
        },
        {
          path: 'volunteers',
          name: 'volunteers',
          component: () => import('../views/VolunteerReview.vue'),
          meta: { title: '志愿者审核', roles: ['SUPER_ADMIN', 'OPERATOR'] },
        },
        {
          path: 'system/users',
          name: 'system-users',
          component: () => import('../views/UserAdmin.vue'),
          meta: { title: '用户与角色', roles: ['SUPER_ADMIN', 'OPERATOR'] },
        },
        {
          path: 'review',
          name: 'review',
          component: () => import('../views/ReviewWorkbench.vue'),
          meta: { title: '复核工作台', roles: REVIEW_ROLES },
        },
      ],
    },
    { path: '/:pathMatch(.*)*', redirect: '/map' },
  ],
})

router.beforeEach(async (to) => {
  if (to.meta.public) {
    return true
  }
  const auth = useAuthStore()
  if (!auth.token) {
    return { name: 'login', query: { redirect: to.fullPath } }
  }
  if (!auth.user) {
    try {
      await auth.loadMe()
    } catch (e) {
      const expired = e instanceof ApiError && e.code === CODE_UNAUTHORIZED
      return { name: 'login', query: { redirect: to.fullPath, reason: expired ? 'expired' : 'offline' } }
    }
  }
  if (!auth.isAdmin) {
    await auth.logout()
    return { name: 'login', query: { reason: 'forbidden' } }
  }
  if (to.meta.roles && !auth.hasAnyRole(to.meta.roles)) {
    return { name: 'map' }
  }
  return true
})

router.afterEach((to) => {
  document.title = to.meta.title ? `${to.meta.title} · 寸步无碍管理端` : '寸步无碍管理端'
})
