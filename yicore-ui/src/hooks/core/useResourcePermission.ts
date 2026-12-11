/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { useUserStore } from '@/store/modules/user'

export interface ResourcePermissions { permissions?: string[] }

/** 服务端返回的资源能力与当前会话权限取交集，缺失时默认拒绝。 */
export function useResourcePermission() {
  const user = useUserStore()
  const can = (permission: string, resource?: ResourcePermissions): boolean =>
    user.hasPermission(permission) && (resource == null || user.session?.superAdmin === true
      || resource.permissions?.includes(permission) === true)
  return { can }
}
