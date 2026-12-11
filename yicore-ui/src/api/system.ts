/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import request from '@/utils/http'
import type { PageResult } from '@/types/common/response'

export interface SystemUser {
  id: string
  username: string
  displayName: string
  enabled: boolean
  mustChangePassword: boolean
  authzRevision: number
  revision: number
  roleIds: string[]
  tenantId: string
  tenantName: string
}
export interface UserRequest {
  username: string
  displayName: string
  enabled: boolean
  password?: string
  roleIds: string[]
  revision?: number
  tenantId?: string
}
export interface SystemRole {
  id: string
  code: string
  name: string
  description: string
  enabled: boolean
  revision: number
  permissions: string[]
  tenantId: string
}
export type RoleRequest = Omit<SystemRole, 'id' | 'revision'> & { revision?: number }
export interface SystemPermission { code: string; name: string; category: string }
export interface SystemMenu {
  id: string
  parentId: string | null
  code: string
  name: string
  type: 'DIRECTORY' | 'PAGE' | 'ACTION'
  componentKey: string | null
  icon: string
  order: number
  visible: boolean
  enabled: boolean
  permission: string | null
  revision: number
  children: SystemMenu[]
}
export type MenuRequest = Omit<SystemMenu, 'id' | 'children' | 'revision'> & { revision?: number }
export interface SessionInfo {
  userId: string
  username: string
  displayName: string
  superAdmin: boolean
  mustChangePassword: boolean
  authzRevision: number
  permissions: string[]
  roleIds: string[]
  menus: SystemMenu[]
  tenantId: string
  tenantName: string
  tenantAdmin: boolean
}

export const fetchSession = () => request.get<SessionInfo>({ url: '/api/auth/me' })
export const changePassword = (currentPassword: string, newPassword: string) =>
  request.post<void>({ url: '/api/auth/password', data: { currentPassword, newPassword } })
export const fetchUsers = (params: { keyword?: string; current: number; size: number; tenantId?: string }) =>
  request.get<PageResult<SystemUser>>({ url: '/api/system/users', params })
export const saveUser = (id: string | undefined, data: UserRequest) => id
  ? request.put<void>({ url: `/api/system/users/${id}`, data })
  : request.post<string>({ url: '/api/system/users', data })
export const deleteUser = (id: string, revision: number) =>
  request.del<void>({ url: `/api/system/users/${id}`, data: { revision } })
export const resetUserPassword = (id: string, password: string, revision: number) =>
  request.post<void>({ url: `/api/system/users/${id}/reset-password`, data: { password, revision } })
export const revokeUserSessions = (id: string, revision: number) =>
  request.post<void>({ url: `/api/system/users/${id}/revoke-sessions`, data: { revision } })
export const fetchRoles = (params: { tenantId?: string; keyword?: string; current?: number; size?: number; ids?: string } = {}) =>
  request.get<PageResult<SystemRole>>({ url: '/api/system/roles', params })
export const fetchPermissions = () => request.get<SystemPermission[]>({ url: '/api/system/permissions' })
export const saveRole = (id: string | undefined, data: RoleRequest) => id
  ? request.put<void>({ url: `/api/system/roles/${id}`, data })
  : request.post<string>({ url: '/api/system/roles', data })
export const deleteRole = (id: string, revision: number) =>
  request.del<void>({ url: `/api/system/roles/${id}`, data: { revision } })
export const fetchMenus = () => request.get<SystemMenu[]>({ url: '/api/system/menus' })
export const fetchPermissionMenus = () => request.get<SystemMenu[]>({ url: '/api/system/permission-menus' })
export const saveMenu = (id: string | undefined, data: MenuRequest) => id
  ? request.put<void>({ url: `/api/system/menus/${id}`, data })
  : request.post<string>({ url: '/api/system/menus', data })
export const deleteMenu = (id: string, revision: number) =>
  request.del<void>({ url: `/api/system/menus/${id}`, data: { revision } })

export type ResourceType = 'FLOW' | 'SCRIPT' | 'COMPONENT' | 'CONNECTION' | 'OPERATION' | 'CONSUMER'
export interface ResourceItem { id: string; name: string; type: ResourceType }
export interface ResourceGrant { type: ResourceType; resourceId: string; permissions: string[] }
export interface AuditEntry {
  id: string; actorId: string | null; actorName: string; action: string
  resourceType: string; resourceId: string; details: string; createdAt: string
}
export const fetchResourceCandidates = (type: ResourceType, keyword: string, current = 1, tenantId?: string) =>
  request.get<PageResult<ResourceItem>>({ url: '/api/system/resources', params: { type, keyword, current, tenantId } })
export const fetchResourceGrants = (roleId: string) =>
  request.get<ResourceGrant[]>({ url: `/api/system/roles/${roleId}/resource-grants` })
export const saveResourceGrant = (roleId: string, type: ResourceType, resourceId: string, permissions: string[], revision: number) =>
  request.put<void>({ url: `/api/system/roles/${roleId}/resource-grants/${type}/${resourceId}`, data: { permissions, revision } })
export const fetchAudit = (params: { keyword: string; current: number; size: number; from?: string; until?: string }) =>
  request.get<PageResult<AuditEntry>>({ url: '/api/system/audit', params })

export interface Tenant { id: string; code: string; name: string; description: string; enabled: boolean; revision: number; userCount: number }
export type TenantRequest = Omit<Tenant, 'id' | 'userCount' | 'revision'> & { revision?: number }
export type TenantResourceType = ResourceType | 'CONSUMER'
export interface TenantResource { id: string; name: string; type: TenantResourceType; tenantId: string; tenantName: string }
export const fetchTenants = () => request.get<Tenant[]>({ url: '/api/system/tenants' })
export const saveTenant = (id: string | undefined, data: TenantRequest) => id
  ? request.put<void>({ url: `/api/system/tenants/${id}`, data })
  : request.post<string>({ url: '/api/system/tenants', data })
export const fetchTenantResources = (params: { type: TenantResourceType; tenantId?: string; keyword: string; current: number }) =>
  request.get<PageResult<TenantResource>>({ url: '/api/system/tenants/resources', params })
export const assignResourceTenant = (resource: TenantResource, tenantId: string) =>
  request.put<void>({ url: `/api/system/tenants/resources/${resource.type}/${resource.id}`, data: { tenantId, expectedTenantId: resource.tenantId } })
