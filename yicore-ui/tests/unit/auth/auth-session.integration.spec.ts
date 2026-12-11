/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { testSession } from '../fixtures/session'

const server = vi.hoisted(() => ({ authenticated: false, get: vi.fn(), post: vi.fn() }))

vi.mock('@/utils/http', () => ({
  default: { get: server.get, post: server.post },
  resolveLoginPath: () => '/login',
  UnauthorizedError: class UnauthorizedError extends Error {}
}))
vi.mock('@/layout/AppLayout.vue', () => ({ default: {} }))
vi.mock('@/views/auth/InitPage.vue', () => ({ default: {} }))
vi.mock('@/views/auth/ServiceUnavailablePage.vue', () => ({ default: {} }))
vi.mock('@/views/engine/flow/index.vue', () => ({ default: {} }))
vi.mock('@/views/engine/script/index.vue', () => ({ default: {} }))

import { clearAuthStatusCache, fetchAuthStatus, login } from '@/api/auth'
import { useUserStore } from '@/store/modules/user'
import LoginPage from '@/views/auth/LoginPage.vue'
import router from '@/router'

beforeEach(async () => {
  vi.restoreAllMocks()
  localStorage.clear()
  sessionStorage.clear()
  setActivePinia(createPinia())
  server.authenticated = false
  server.get.mockReset().mockImplementation(async ({ url }: { url: string }) => url === '/api/auth/me' ? testSession() : ({
    initialized: true,
    authenticated: server.authenticated
  }))
  server.post.mockReset().mockImplementation(async ({ url }: { url: string }) => {
    server.authenticated = url === '/api/auth/login'
    return { username: 'alice' }
  })
  clearAuthStatusCache()
  await router.push('/login?redirect=/engine/script?name=demo%23editor')
})

afterEach(() => {
  vi.restoreAllMocks()
  clearAuthStatusCache()
})

describe('real authentication cache and route guard', () => {
  it('rechecks the cookie session after login and opens the protected target', async () => {
    expect(await fetchAuthStatus()).toEqual({ initialized: true, authenticated: false })
    expect(server.get).toHaveBeenCalledTimes(1)

    const response = await login({ username: 'alice', password: 'secret1' })
    const user = useUserStore()
    user.setLoginStatus(true)
    user.setUserInfo({ username: response.username })
    await router.replace('/engine/script?name=demo#editor')

    expect(router.currentRoute.value.fullPath).toBe('/engine/script?name=demo#editor')
    expect(server.get).toHaveBeenCalledTimes(3)
  })

  it.each(['SecurityError', 'QuotaExceededError'])('completes login when identity caching raises %s', async name => {
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('identity cache unavailable', name)
    })
    const wrapper = mount(LoginPage, {
      global: { plugins: [router, ElementPlus, createPinia()] }
    })
    await wrapper.get('input[autocomplete="username"]').setValue('alice')
    await wrapper.get('input[autocomplete="current-password"]').setValue('secret1')
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(router.currentRoute.value.path).toBe('/engine/script')
    expect(useUserStore().isLogin).toBe(true)
    expect(useUserStore().info.username).toBe('alice')
    expect(wrapper.get('button[type="submit"]').attributes('aria-busy')).not.toBe('true')
    wrapper.unmount()
  })

  it('clears the in-memory session and auth cache when browser storage is blocked during logout', async () => {
    const user = useUserStore()
    user.setLoginStatus(true)
    user.setUserInfo({ username: 'alice', userId: '1' })
    server.authenticated = true
    clearAuthStatusCache()
    expect((await fetchAuthStatus()).authenticated).toBe(true)
    window.history.replaceState({}, '', '/login')
    vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(() => {
      throw new DOMException('storage blocked', 'SecurityError')
    })

    await expect(user.logOut()).resolves.toBe(true)

    expect(user.isLogin).toBe(false)
    expect('accessToken' in user).toBe(false)
    expect(user.info).toEqual({})
    expect((await fetchAuthStatus()).authenticated).toBe(false)
  })

  it.each([
    ['503', new Error('Request failed with status code 503')],
    ['network interruption', new TypeError('Failed to fetch')]
  ])('keeps the session and identity after logout %s, then allows retry', async (_label, error) => {
    const user = useUserStore()
    user.setLoginStatus(true)
    user.setUserInfo({ username: 'alice', userId: '1' })
    server.authenticated = true
    clearAuthStatusCache()
    await fetchAuthStatus()
    window.history.replaceState({}, '', '/login')
    server.post.mockRejectedValueOnce(error)

    const result = await user.logOut()
    expect(user.isLogin).toBe(true)
    expect(result).toBe(false)
    expect(user.info.username).toBe('alice')
    expect(localStorage.getItem('yicore_username')).toBe('alice')
    expect((await fetchAuthStatus()).authenticated).toBe(true)
    expect(user.logoutError).toContain('重试退出')
    expect(user.loggingOut).toBe(false)

    expect(await user.logOut()).toBe(true)
    expect(user.info).toEqual({})
    expect(user.logoutError).toBe('')
  })

  it('aborts a timed-out logout without claiming success or clearing the session', async () => {
    vi.useFakeTimers()
    try {
      const user = useUserStore()
      user.setLoginStatus(true)
      user.setUserInfo({ username: 'alice' })
      window.history.replaceState({}, '', '/login')
      let rejectPending: (error: Error) => void = () => undefined
      server.post.mockImplementationOnce(() => new Promise((_resolve, reject) => {
        rejectPending = reject
      }))
      const result = user.logOut()
      await vi.advanceTimersByTimeAsync(1500)

      const completed = await result
      expect(user.isLogin).toBe(true)
      expect(completed).toBe(false)
      expect(server.post.mock.calls[0]?.[0].signal.aborted).toBe(true)
      expect(user.info.username).toBe('alice')
      expect(user.logoutError).toContain('超时')
      expect(user.loggingOut).toBe(false)
      // Even a transport that rejects after the timeout must have a rejection handler.
      rejectPending(new Error('late network failure'))
      await Promise.resolve()
    } finally {
      vi.useRealTimers()
    }
  })

  it('treats a server-confirmed 401 as an already invalid session', async () => {
    const user = useUserStore()
    user.setLoginStatus(true)
    user.setUserInfo({ username: 'alice' })
    window.history.replaceState({}, '', '/login')
    const { UnauthorizedError } = await import('@/utils/http')
    server.post.mockRejectedValueOnce(new UnauthorizedError('session revoked'))

    expect(await user.logOut()).toBe(true)
    expect(user.isLogin).toBe(false)
    expect(user.info).toEqual({})
    expect(user.logoutError).toBe('')
  })
})
