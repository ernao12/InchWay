import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { request, tokenStorage } from '../api/http'
import type { LoginResult, UserView } from '../api/types'

/** 能进管理端的角色，与后端 Role.ADMIN_ROLES 一致。 */
const ADMIN_ROLES = ['SUPER_ADMIN', 'OPERATOR', 'REVIEWER', 'ORG_HANDLER']

export const useAuthStore = defineStore('auth', () => {
  const token = ref<string | null>(tokenStorage.get())
  const user = ref<UserView | null>(null)
  const isAdmin = computed(() => user.value !== null && ADMIN_ROLES.includes(user.value.role))

  /** 当前用户的角色是否在给定列表里（一个用户只有一个角色）。 */
  function hasAnyRole(roles: readonly string[]): boolean {
    return user.value !== null && roles.includes(user.value.role)
  }

  async function login(username: string, password: string): Promise<UserView> {
    const result = await request<LoginResult>({ method: 'POST', url: '/auth/login', data: { username, password } })
    token.value = result.token
    tokenStorage.set(result.token)
    user.value = result.user
    return result.user
  }

  async function loadMe(): Promise<UserView> {
    const me = await request<UserView>({ url: '/auth/me' })
    user.value = me
    return me
  }

  async function logout(): Promise<void> {
    try {
      await request<null>({ method: 'POST', url: '/auth/logout' })
    } catch {
      // 令牌可能已经过期，本地照样清掉
    } finally {
      clear()
    }
  }

  function clear(): void {
    token.value = null
    user.value = null
    tokenStorage.clear()
  }

  return { token, user, isAdmin, hasAnyRole, login, loadMe, logout, clear }
})
