import { request } from './http'
import type { AdminUserPage, ChangeRoleRequest, UserRole, VolunteerPage, VolunteerStatus, VolunteerView } from './types'

/** 用户与角色（/system/users）：运营能看，只有超级管理员能改。 */
export function fetchUsers(q: { role?: UserRole; keyword?: string; page?: number; size?: number }): Promise<AdminUserPage> {
  return request<AdminUserPage>({ url: '/admin/users', params: { size: 50, ...q } })
}

export function changeRole(id: number, body: ChangeRoleRequest): Promise<null> {
  return request<null>({ method: 'PUT', url: `/admin/users/${id}/role`, data: body })
}

export function disableUser(id: number): Promise<null> {
  return request<null>({ method: 'POST', url: `/admin/users/${id}/disable` })
}

export function enableUser(id: number): Promise<null> {
  return request<null>({ method: 'POST', url: `/admin/users/${id}/enable` })
}

/** 志愿者审核（/volunteers）：运营和超级管理员。 */
export function fetchVolunteers(q: { status?: VolunteerStatus; page?: number; size?: number }): Promise<VolunteerPage> {
  return request<VolunteerPage>({ url: '/admin/volunteers', params: { size: 50, ...q } })
}

export function approveVolunteer(userId: number): Promise<VolunteerView> {
  return request<VolunteerView>({ method: 'POST', url: `/admin/volunteers/${userId}/approve` })
}

export function rejectVolunteer(userId: number, comment: string): Promise<VolunteerView> {
  return request<VolunteerView>({ method: 'POST', url: `/admin/volunteers/${userId}/reject`, data: { comment } })
}

export function suspendVolunteer(userId: number, comment?: string): Promise<VolunteerView> {
  return request<VolunteerView>({ method: 'POST', url: `/admin/volunteers/${userId}/suspend`, data: { comment } })
}
