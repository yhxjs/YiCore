/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { AxiosError } from 'axios'
import { UnauthorizedError } from '@/utils/http'
import { createPinia, setActivePinia } from 'pinia'
import { testSession } from '../fixtures/session'

const authState = vi.hoisted(() => ({
  fetchAuthStatus: vi.fn(), fetchSession: vi.fn()
}))

vi.mock('@/api/auth', () => ({
  fetchAuthStatus: authState.fetchAuthStatus
}))

vi.mock('@/layout/AppLayout.vue', () => ({ default: {} }))
vi.mock('@/api/system', () => ({ fetchSession: authState.fetchSession }))
vi.mock('@/views/auth/LoginPage.vue', () => ({ default: {} }))
vi.mock('@/views/auth/InitPage.vue', () => ({ default: {} }))
vi.mock('@/views/auth/ServiceUnavailablePage.vue', () => ({ default: {} }))
vi.mock('@/views/engine/flow/index.vue', () => ({ default: {} }))
vi.mock('@/views/engine/script/index.vue', () => ({ default: {} }))

import router from '@/router'

beforeEach(async () => {
  setActivePinia(createPinia())
  authState.fetchSession.mockReset().mockResolvedValue(testSession())
  authState.fetchAuthStatus.mockReset().mockResolvedValue({ initialized: true, authenticated: false })
  await router.push('/login')
  authState.fetchAuthStatus.mockClear()
})

describe('authorization route boundaries', () => {
  it('rejects a direct URL without the required permission', async () => {
    authState.fetchAuthStatus.mockResolvedValue({ initialized: true, authenticated: true })
    authState.fetchSession.mockResolvedValue(testSession({ permissions: ['flow:read'] }))
    await router.push('/engine/script')
    expect(router.currentRoute.value.path).toBe('/forbidden')
  })
  it('has a stable destination when there are no accessible menus', async () => {
    authState.fetchAuthStatus.mockResolvedValue({ initialized: true, authenticated: true })
    authState.fetchSession.mockResolvedValue(testSession({ permissions: [], menus: [] }))
    await router.push('/')
    expect(router.currentRoute.value.path).toBe('/forbidden')
  })
  it('requires password change before any business route', async () => {
    authState.fetchAuthStatus.mockResolvedValue({ initialized: true, authenticated: true })
    authState.fetchSession.mockResolvedValue(testSession({ mustChangePassword: true }))
    await router.push('/engine/flows')
    expect(router.currentRoute.value.path).toBe('/account/password')
  })
  it('uses current permissions on every subsequent navigation', async () => {
    authState.fetchAuthStatus.mockResolvedValue({ initialized: true, authenticated: true })
    await router.push('/engine/script')
    authState.fetchSession.mockResolvedValue(testSession({ permissions: [] }))
    await router.push('/engine/flows')
    expect(router.currentRoute.value.path).toBe('/forbidden')
  })
})

describe('authentication route guard failures', () => {
  it.each([
    ['503', new Error('Request failed with status code 503')],
    ['network interruption', new TypeError('Failed to fetch')],
    ['timeout', Object.assign(new Error('timeout'), { code: 'ECONNABORTED' })]
  ])('sends the user to the login retry surface after %s', async (_label, failure) => {
    authState.fetchAuthStatus.mockRejectedValue(failure)

    await router.push('/engine/flows')

    expect(router.currentRoute.value.path).toBe('/login')
    expect(router.currentRoute.value.query.redirect).toBe('/engine/flows')
    expect(router.currentRoute.value.query.authStatus).toBe('unavailable')
    expect(authState.fetchAuthStatus).toHaveBeenCalledTimes(1)
  })

  it('preserves the target query and fragment while blocking the protected route', async () => {
    authState.fetchAuthStatus.mockRejectedValue(new Error('service unavailable'))
    const target = '/engine/script?name=demo%20script#editor'

    await router.push(target)

    expect(router.currentRoute.value.query.redirect).toBe(target)
    expect(router.currentRoute.value.matched.some(route => route.meta.requiresAuth)).toBe(false)
  })
})

describe('authentication route guard initialization', () => {
  it('allows an authenticated cookie session to access its target', async () => {
    authState.fetchAuthStatus.mockResolvedValue({ initialized: true, authenticated: true })

    await router.push('/engine/script?name=demo#editor')

    expect(router.currentRoute.value.fullPath).toBe('/engine/script?name=demo#editor')
  })

  it('requires login when the service is initialized but the session is absent', async () => {
    authState.fetchAuthStatus.mockResolvedValue({ initialized: true, authenticated: false })

    await router.push('/engine/script')

    expect(router.currentRoute.value.path).toBe('/login')
    expect(router.currentRoute.value.query.redirect).toBe('/engine/script')
  })

  it('requires initialization even when the session is authenticated', async () => {
    authState.fetchAuthStatus.mockResolvedValue({ initialized: false, authenticated: true })

    await router.push('/engine/script')

    expect(router.currentRoute.value.path).toBe('/init')
  })

  it('shows the unavailable state before initialization can be confirmed', async () => {
    authState.fetchAuthStatus.mockRejectedValue(new Error('service unavailable'))

    await router.push('/init')

    expect(router.currentRoute.value.path).toBe('/service-unavailable')
    expect(router.currentRoute.value.query.redirect).toBe('/init')
  })

  it.each([
    ['HTTP 401', Object.assign(new AxiosError('Unauthorized'), { response: { status: 401 } })],
    ['business 401', new UnauthorizedError('Unauthorized')]
  ])('requires login without a redirect loop for %s', async (_label, error) => {
    authState.fetchAuthStatus.mockRejectedValue(error)

    await router.push('/engine/flows')

    expect(router.currentRoute.value.path).toBe('/login')
    expect(router.currentRoute.value.query.redirect).toBe('/engine/flows')
    expect(router.currentRoute.value.query.authStatus).toBeUndefined()
  })
})
