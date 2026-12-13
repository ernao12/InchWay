import type { UserView } from '../api/types'

const TOKEN_KEY = 'inchway.token'
const USER_KEY = 'inchway.user'

export function getToken(): string | null {
  const token: unknown = uni.getStorageSync(TOKEN_KEY)
  return typeof token === 'string' && token ? token : null
}

export function getUser(): UserView | null {
  const user: unknown = uni.getStorageSync(USER_KEY)
  return user && typeof user === 'object' ? (user as UserView) : null
}

export function saveSession(token: string, user: UserView): void {
  uni.setStorageSync(TOKEN_KEY, token)
  uni.setStorageSync(USER_KEY, user)
}

/** 只更新缓存的用户信息（令牌不变）。 */
export function saveUser(user: UserView): void {
  uni.setStorageSync(USER_KEY, user)
}

export function clearSession(): void {
  uni.removeStorageSync(TOKEN_KEY)
  uni.removeStorageSync(USER_KEY)
}

/** 没登录就回登录页；返回是否已登录。 */
export function requireLogin(): boolean {
  if (getToken()) {
    return true
  }
  uni.reLaunch({ url: '/pages/login/login' })
  return false
}
