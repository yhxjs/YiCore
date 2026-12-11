/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import type { Page } from '@playwright/test'
import type { SessionInfo } from '../../src/api/system'

/** 工作台行为测试显式使用管理员；权限隔离用例覆盖受限会话。 */
export function mockAdministratorSession(): SessionInfo {
  const pages = [
    ['EngineFlows', '业务流程', 'flow:read'], ['EngineScript', '脚本管理', 'script:read'],
    ['EngineDataOperations', '数据操作', 'datasource:read'], ['EngineConnections', '数据连接', 'connection:read'], ['EngineComponents', '业务组件', 'component:read'], ['EngineTrace', '执行轨迹', 'trace:read'],
    ['EngineMetrics', '指标大盘', 'metrics:read'], ['EngineDebug', '试跑调试', 'flow:execute'],
    ['EngineInteractionConfig', '交互配置', 'interaction:read'],
    ['SystemUsers', '用户管理', 'system:user:read'], ['SystemRoles', '角色管理', 'system:role:read'],
    ['SystemMenus', '菜单管理', 'system:menu:read'], ['SystemGrants', '资源授权', 'system:resource:grant'],
    ['SystemAudit', '操作审计', 'system:audit:read']
  ] as const
  return {
    tenantId: '1', tenantName: '平台空间', tenantAdmin: false,
    userId: '1', username: 'alice', displayName: 'alice', superAdmin: true,
    mustChangePassword: false, authzRevision: 1, roleIds: ['1'], permissions: [],
    menus: pages.map(([componentKey, name, permission], order) => ({
      id: componentKey, parentId: null, code: componentKey, name, type: 'PAGE', componentKey,
      permission, icon: '', order, visible: true, enabled: true, revision: 1, children: []
    }))
  }
}

/** 与服务端契约一致：Cookie 对页面 JavaScript 不可读，测试通过浏览器上下文观察。 */
export async function hasMockSessionCookie(page: Page): Promise<boolean> {
  return (await page.context().cookies()).some(cookie =>
    cookie.name === 'yicore_token' && cookie.value.length > 0
  )
}

export async function setMockSessionCookie(page: Page, token: string): Promise<void> {
  await page.context().addCookies([{
    name: 'yicore_token',
    value: token,
    url: 'http://127.0.0.1:4181',
    httpOnly: true,
    sameSite: 'Strict'
  }])
}
