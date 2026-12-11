/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { describe, expect, it } from 'vitest'
import { useResourcePermission } from '@/hooks/core/useResourcePermission'
import { useUserStore } from '@/store/modules/user'
import { buildPermissionTree } from '@/views/system/permission-tree'
import { installTestSession, testMenu } from '../fixtures/session'

describe('resource capability display', () => {
  it('requires both a current session capability and a grant for the resource', () => {
    installTestSession(['flow:read', 'flow:edit'])
    const { can } = useResourcePermission()
    expect(can('flow:edit', {})).toBe(false)
    expect(can('flow:edit', { permissions: ['flow:read'] })).toBe(false)
    expect(can('flow:edit', { permissions: ['flow:edit'] })).toBe(true)
    useUserStore().session!.permissions = ['flow:read']
    expect(can('flow:edit', { permissions: ['flow:edit'] })).toBe(false)
  })
  it('retains registered actions without menus and never duplicates a capability', () => {
    const permissions = ['flow:read', 'flow:edit', 'flow:execute', 'component:use'].map(code => ({ code, name: code, category: code.split(':')[0]! }))
    const tree = buildPermissionTree([testMenu('EngineFlows', 'flow:read'), testMenu('EngineDebug', 'flow:execute')], permissions, code => code !== 'flow:edit')
    const leaves = tree.flatMap(node => node.children ?? [])
    expect(leaves.map(node => node.id).sort()).toEqual(permissions.map(p => p.code).sort())
    expect(leaves.find(node => node.id === 'flow:edit')!.disabled).toBe(true)
  })
})
