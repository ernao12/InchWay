import { reactive } from 'vue'
import { CONSENT_POLICY_VERSION, fetchConsents, grantConsent } from '../api/consent'
import { ApiError, CONSENT_REQUIRED_HELP, CONSENT_REQUIRED_PROFILE, errorMessage } from '../api/http'
import type { ConsentScope, ConsentView, Profile } from '../api/types'
import { getToken } from './session'

/** 路线页记住的出行画像键名。 */
export const ROUTE_PROFILE_KEY = 'inchway.route.profile'

const SENSITIVE_PROFILES: ReadonlySet<Profile> = new Set(['WC_M', 'WC_E', 'VI', 'ELD'])

export function isSensitiveProfile(profile: Profile): boolean {
  return SENSITIVE_PROFILES.has(profile)
}

/** 撤回 PROFILE 后，本地记住的画像如果是敏感画像，改为婴儿车 STR。 */
export function resetSensitiveProfileStorage(): void {
  const saved = uni.getStorageSync(ROUTE_PROFILE_KEY) as Profile | ''
  if (saved && isSensitiveProfile(saved)) {
    uni.setStorageSync(ROUTE_PROFILE_KEY, 'STR')
  }
}

export function isConsentError(e: unknown, scope: ConsentScope): boolean {
  if (!(e instanceof ApiError)) {
    return false
  }
  return scope === 'HELP' ? e.code === CONSENT_REQUIRED_HELP : e.code === CONSENT_REQUIRED_PROFILE
}

// 同一次运行内的授权状态缓存（按令牌隔离，切换账号自动失效）
let cachedToken: string | null = null
let cachedConsents: Map<ConsentScope, ConsentView> | null = null

export function invalidateConsentCache(): void {
  cachedToken = null
  cachedConsents = null
}

export function setCachedConsents(list: ConsentView[]): void {
  cachedToken = getToken()
  cachedConsents = new Map(list.map((item) => [item.scope, item]))
}

export function setCachedConsent(item: ConsentView): void {
  if (cachedToken !== getToken() || !cachedConsents) {
    cachedToken = getToken()
    cachedConsents = new Map()
  }
  cachedConsents.set(item.scope, item)
}

async function loadConsent(scope: ConsentScope, forceRefresh: boolean): Promise<ConsentView> {
  const token = getToken()
  if (forceRefresh || cachedToken !== token || !cachedConsents || !cachedConsents.has(scope)) {
    const list = await fetchConsents()
    setCachedConsents(list)
  }
  const item = cachedConsents?.get(scope)
  if (!item) {
    throw new ApiError('NOT_FOUND', '未找到对应的隐私授权项')
  }
  return item
}

export interface ConsentDialogState {
  visible: boolean
  item: ConsentView | null
  submitting: boolean
  error: string
}

/** 供页面里的 <ConsentDialog /> 绑定的共享弹窗状态。 */
export const consentDialogState = reactive<ConsentDialogState>({
  visible: false,
  item: null,
  submitting: false,
  error: '',
})

let pendingResolve: ((agreed: boolean) => void) | null = null

function settleDialog(agreed: boolean): void {
  const resolve = pendingResolve
  pendingResolve = null
  consentDialogState.visible = false
  consentDialogState.submitting = false
  consentDialogState.error = ''
  resolve?.(agreed)
}

/**
 * 确保当前用户已同意指定范围（SEC-05）：
 * 1) 先查缓存/服务端状态，已同意直接返回 true；
 * 2) 未同意时弹出单独同意框，点“同意”后调用 PUT 接口并返回 true，点“不同意”返回 false。
 */
export async function ensureConsent(scope: ConsentScope, forceRefresh = false): Promise<boolean> {
  const item = await loadConsent(scope, forceRefresh)
  if (item.granted) {
    return true
  }
  if (pendingResolve) {
    settleDialog(false)
  }
  consentDialogState.item = item
  consentDialogState.error = ''
  consentDialogState.submitting = false
  consentDialogState.visible = true
  return new Promise<boolean>((resolve) => {
    pendingResolve = resolve
  })
}

export async function confirmConsentDialog(): Promise<void> {
  const item = consentDialogState.item
  if (!item || consentDialogState.submitting) {
    return
  }
  consentDialogState.submitting = true
  consentDialogState.error = ''
  try {
    const updated = await grantConsent(item.scope, CONSENT_POLICY_VERSION)
    setCachedConsent(updated)
    settleDialog(true)
  } catch (e) {
    consentDialogState.submitting = false
    consentDialogState.error = errorMessage(e, '提交同意失败，请稍后再试')
  }
}

export function declineConsentDialog(): void {
  if (consentDialogState.submitting) {
    return
  }
  settleDialog(false)
}
