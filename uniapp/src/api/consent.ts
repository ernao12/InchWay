import { request } from './http'
import type { ConsentScope, ConsentView } from './types'

/** 当前单独同意文本版本号（与后端 ConsentService.POLICY_VERSION 一致）。 */
export const CONSENT_POLICY_VERSION = 'v1'

export function fetchConsents(): Promise<ConsentView[]> {
  return request<ConsentView[]>({ url: '/me/consents' })
}

export function grantConsent(scope: ConsentScope, policyVersion = CONSENT_POLICY_VERSION): Promise<ConsentView> {
  return request<ConsentView>({
    url: `/me/consents/${scope}`,
    method: 'PUT',
    data: { policyVersion },
  })
}

export function revokeConsent(scope: ConsentScope): Promise<ConsentView> {
  return request<ConsentView>({
    url: `/me/consents/${scope}`,
    method: 'DELETE',
  })
}
