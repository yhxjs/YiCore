/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import type { SessionInfo, SystemMenu } from '@/api/system'
import { createPinia, setActivePinia } from 'pinia'
import { useUserStore } from '@/store/modules/user'

export function installTestSession(permissions: string[], overrides: Partial<SessionInfo> = {}) {
  const pinia = createPinia()
  setActivePinia(pinia)
  useUserStore(pinia).session = testSession({ permissions, ...overrides })
  return pinia
}

export function testMenu(key: string, permission: string, name = key): SystemMenu {
  return { id: key, parentId: null, code: key, name, type: 'PAGE', componentKey: key, icon: '', order: 0, visible: true, enabled: true, permission, revision: 1, children: [] }
}
export function testSession(overrides: Partial<SessionInfo> = {}): SessionInfo {
  return {
    tenantId: '1', tenantName: '平台空间', tenantAdmin: false,
    userId: '1', username: 'alice', displayName: 'Alice', superAdmin: false, mustChangePassword: false, authzRevision: 1,
    roleIds: ['2'], permissions: ['flow:read', 'script:read', 'interaction:read'],
    menus: [testMenu('EngineFlows', 'flow:read', '规则流程'), testMenu('EngineScript', 'script:read', '脚本开发'), testMenu('EngineInteractionConfig', 'interaction:read', '业务接入')],
    ...overrides
  }
}
