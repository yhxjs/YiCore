/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import type { SystemMenu, SystemPermission } from '@/api/system'

export interface PermissionTreeNode { id: string; label: string; disabled: boolean; children?: PermissionTreeNode[] }

/** 权限码只出现一次。未配置菜单的已注册能力仍可授权。 */
export function buildPermissionTree(menus: SystemMenu[], permissions: SystemPermission[], allowed: (code: string) => boolean): PermissionTreeNode[] {
  const assigned = new Set<string>()
  const leaf = (permission: SystemPermission): PermissionTreeNode => {
    assigned.add(permission.code)
    return { id: permission.code, label: permission.name, disabled: !allowed(permission.code) }
  }
  const visit = (menu: SystemMenu): PermissionTreeNode | null => {
    const exact = permissions.find(p => p.code === menu.permission)
    if (menu.type === 'ACTION') return exact && !assigned.has(exact.code) ? leaf(exact) : null
    const children: PermissionTreeNode[] = []
    if (exact && !assigned.has(exact.code)) children.push(leaf(exact))
    children.push(...menu.children.map(visit).filter((node): node is PermissionTreeNode => node != null))
    if (menu.type === 'PAGE' && menu.permission) {
      const segments = menu.permission.split(':')
      const prefix = segments.slice(0, segments[0] === 'system' ? 2 : 1).join(':') + ':'
      children.push(...permissions.filter(p => p.code.startsWith(prefix) && !assigned.has(p.code)).map(leaf))
    }
    return children.length ? { id: `menu:${menu.id}`, label: menu.name, disabled: children.every(p => p.disabled), children } : null
  }
  const result = menus.map(visit).filter((node): node is PermissionTreeNode => node != null)
  const rest = permissions.filter(p => !assigned.has(p.code)).map(leaf)
  if (rest.length) result.push({ id: 'other-capabilities', label: '其他已注册能力', disabled: rest.every(p => p.disabled), children: rest })
  return result
}
