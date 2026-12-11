/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import type { SystemMenu } from '@/api/system'

/** 服务端只提供稳定标识，页面路径与模块始终由本地白名单决定。 */
export const registeredPages = {
  SystemTenants: { path: '/system/tenants', title: '租户管理', permission: 'system:tenant:read', component: () => import('@/views/system/TenantsPage.vue') },
  EngineConnections: { path: '/engine/connections', title: '数据连接', permission: 'connection:read', component: () => import('@/views/engine/data-access/ConnectionsPage.vue') },
  EngineDataOperations: { path: '/engine/data-operations', title: '数据操作', permission: 'datasource:read', component: () => import('@/views/engine/data-access/OperationsPage.vue') },
  EngineFlows: { path: '/engine/flows', title: '业务流程', permission: 'flow:read', component: () => import('@/views/engine/flow/index.vue') },
  EngineComponents: { path: '/engine/components', title: '业务组件', permission: 'component:read', component: () => import('@/views/engine/component/index.vue') },
  EngineDecisionTables: { path: '/engine/decision-tables', title: '决策表', permission: 'component:read', component: () => import('@/views/engine/decision-table/index.vue') },
  EngineScript: { path: '/engine/script', title: '脚本开发', permission: 'script:read', component: () => import('@/views/engine/script/index.vue') },
  EngineTrace: { path: '/engine/trace', title: '执行轨迹', permission: 'trace:read', component: () => import('@/views/engine/trace/index.vue') },
  EngineMetrics: { path: '/engine/metrics', title: '运行指标', permission: 'metrics:read', component: () => import('@/views/engine/metrics/index.vue') },
  EngineDebug: { path: '/engine/debug', title: '试跑调试', permission: 'flow:execute', component: () => import('@/views/engine/debug/index.vue') },
  EngineInteractionConfig: { path: '/engine/interaction-config', title: '业务接入', permission: 'interaction:read', component: () => import('@/views/engine/interaction/index.vue') },
  SystemUsers: { path: '/system/users', title: '用户管理', permission: 'system:user:read', component: () => import('@/views/system/UsersPage.vue') },
  SystemRoles: { path: '/system/roles', title: '角色管理', permission: 'system:role:read', component: () => import('@/views/system/RolesPage.vue') },
  SystemMenus: { path: '/system/menus', title: '菜单管理', permission: 'system:menu:read', component: () => import('@/views/system/MenusPage.vue') },
  SystemGrants: { path: '/system/grants', title: '资源授权', permission: 'system:resource:grant', component: () => import('@/views/system/GrantsPage.vue') },
  SystemAudit: { path: '/system/audit', title: '操作审计', permission: 'system:audit:read', component: () => import('@/views/system/AuditPage.vue') }
} as const

export function registeredPage(key: string | null) {
  return key && Object.hasOwn(registeredPages, key) ? registeredPages[key as keyof typeof registeredPages] : undefined
}

export interface NavigationItem {
  id: string
  title: string
  path?: string
  children: NavigationItem[]
}

export function navigationItems(menus: SystemMenu[], allows: (permission: string) => boolean): NavigationItem[] {
  return menus.flatMap((menu) => {
    if (!menu.enabled || !menu.visible || menu.type === 'ACTION' || (menu.permission && !allows(menu.permission))) return []
    if (menu.type === 'DIRECTORY') {
      const children = navigationItems(menu.children, allows)
      return children.length ? [{ id: menu.id, title: menu.name, children }] : []
    }
    const page = registeredPage(menu.componentKey)
    return page && allows(page.permission) ? [{ id: menu.id, title: menu.name, path: page.path, children: [] }] : []
  })
}

export function firstMenuPath(items: NavigationItem[]): string {
  for (const item of items) {
    if (item.path) return item.path
    const nested = firstMenuPath(item.children)
    if (nested !== '/forbidden') return nested
  }
  return '/forbidden'
}
