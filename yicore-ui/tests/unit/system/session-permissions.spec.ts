/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { createPinia, setActivePinia } from 'pinia'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { testMenu, testSession } from '../fixtures/session'
import type { SessionInfo } from '@/api/system'

const server = vi.hoisted(() => ({ fetchSession: vi.fn() }))
vi.mock('@/api/system', () => ({ fetchSession: server.fetchSession }))
vi.mock('@/api/auth', () => ({ clearAuthStatusCache: vi.fn(), logout: vi.fn() }))
import { useUserStore } from '@/store/modules/user'
import { firstMenuPath, navigationItems } from '@/router/pages'

beforeEach(() => { setActivePinia(createPinia()); server.fetchSession.mockReset(); localStorage.clear() })

describe('session permission lifecycle', () => {
  it('defaults to deny even when a username remains in local storage', () => {
    localStorage.setItem('yicore_username', 'administrator')
    const user = useUserStore()
    expect(user.info.username).toBe('administrator')
    expect(user.hasPermission('system:user:manage')).toBe(false)
  })

  it('deduplicates in-flight loading but refreshes permissions on the next request', async () => {
    server.fetchSession.mockResolvedValue(testSession({ permissions: ['flow:edit'] }))
    const user = useUserStore()
    await Promise.all([user.loadSession(), user.loadSession()])
    expect(server.fetchSession).toHaveBeenCalledTimes(1)
    expect(user.info.username).toBe(testSession().username)
    expect(user.info).not.toHaveProperty('userName')
    expect(user.hasPermission('flow:edit')).toBe(true)
    server.fetchSession.mockResolvedValue(testSession({ permissions: [] }))
    await user.loadSession()
    expect(server.fetchSession).toHaveBeenCalledTimes(2)
    expect(user.hasPermission('flow:edit')).toBe(false)
  })

  it('cannot restore permissions from an old response after logout', async () => {
    let deliver!: (session: SessionInfo) => void
    server.fetchSession.mockReturnValue(new Promise<SessionInfo>(resolve => { deliver = resolve }))
    const user = useUserStore()
    const pending = user.loadSession()
    const rejected = expect(pending).rejects.toThrow('会话已失效')
    user.expireSession()
    deliver(testSession({ superAdmin: true }))
    await rejected
    expect(user.isLogin).toBe(false)
    expect(user.session).toBeNull()
    expect(user.info).toEqual({})
  })

  it('clears stale authority after a refresh failure and blocks operations during forced password change', async () => {
    const user = useUserStore()
    server.fetchSession.mockResolvedValue(testSession({ superAdmin: true }))
    await user.loadSession()
    server.fetchSession.mockRejectedValueOnce(new Error('unavailable'))
    await expect(user.loadSession()).rejects.toThrow('unavailable')
    expect(user.hasPermission('flow:edit')).toBe(false)
    server.fetchSession.mockResolvedValue(testSession({ superAdmin: true, mustChangePassword: true }))
    await user.loadSession()
    expect(user.hasPermission('system:user:manage')).toBe(false)
  })
})

describe('registered navigation', () => {
  it('rejects an arbitrary module path and a mismatched page permission', () => {
    const menus = [testMenu('../../private.vue', 'flow:read'), testMenu('SystemUsers', 'flow:read')]
    expect(navigationItems(menus, permission => permission === 'flow:read')).toEqual([])
    expect(firstMenuPath([])).toBe('/forbidden')
  })
  it('preserves nested directories and removes hidden or empty entries', () => {
    const directory = { ...testMenu('directory', ''), type: 'DIRECTORY' as const, componentKey: null, permission: null,
      children: [testMenu('EngineFlows', 'flow:read'), { ...testMenu('EngineScript', 'script:read'), visible: false }] }
    const menu = navigationItems([directory], () => true)
    expect(menu[0]?.children).toHaveLength(1)
    expect(firstMenuPath(menu)).toBe('/engine/flows')
    expect(navigationItems([directory], () => false)).toEqual([])
  })
})
