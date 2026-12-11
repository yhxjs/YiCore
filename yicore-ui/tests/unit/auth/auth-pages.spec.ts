/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { Component } from 'vue'

import InitPage from '@/views/auth/InitPage.vue'
import LoginPage from '@/views/auth/LoginPage.vue'

const authState = vi.hoisted(() => ({
  login: vi.fn(),
  initAdmin: vi.fn(),
  clearAuthStatusCache: vi.fn(),
  setLoginStatus: vi.fn(),
  setUserInfo: vi.fn()
}))

vi.mock('@/api/auth', () => ({
  login: authState.login,
  initAdmin: authState.initAdmin,
  clearAuthStatusCache: authState.clearAuthStatusCache
}))

vi.mock('@/store/modules/user', () => ({
  useUserStore: () => ({
    setLoginStatus: authState.setLoginStatus,
    setUserInfo: authState.setUserInfo
  })
}))

async function mountAuth(
  component: Component,
  path: string
): Promise<{ wrapper: VueWrapper; router: Router }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', component: { template: '<div>home</div>' } },
      { path: '/login', component: LoginPage },
      { path: '/init', component: InitPage },
      { path: '/engine/flows', component: { template: '<div>chains</div>' } },
      { path: '/engine/script', component: { template: '<div>scripts</div>' } }
    ]
  })
  await router.push(path)
  await router.isReady()
  const wrapper = mount(component, {
    attachTo: document.body,
    global: { plugins: [router, ElementPlus] }
  })
  return { wrapper, router }
}

beforeEach(() => {
  vi.clearAllMocks()
})

describe('auth page structure', () => {
  it.each([
    [LoginPage, '/login', '登录'],
    [InitPage, '/init', '初始化管理员']
  ])('renders the shared shell for %s', async (component, path, heading) => {
    const { wrapper } = await mountAuth(component as Component, path)

    expect(wrapper.find('[data-testid="auth-shell"]').exists()).toBe(true)
    expect(wrapper.get('h1').text()).toBe(heading)
    expect(wrapper.get('.auth-shell__brand-name').text()).toContain('奕枢')
    const mark = wrapper.get('img.auth-shell__mark')
    expect(mark.attributes('src')).toBe('/yicore-mark.png')
    expect(mark.attributes('alt')).toBe('')
    expect(mark.attributes('aria-hidden')).toBe('true')

    wrapper.unmount()
  })

  it('does not request login for an empty form', async () => {
    const { wrapper } = await mountAuth(LoginPage, '/login')

    await wrapper.get('input[autocomplete="username"]').trigger('blur')
    await wrapper.get('input[autocomplete="current-password"]').trigger('blur')
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(authState.login).not.toHaveBeenCalled()
    await vi.waitFor(() => expect(wrapper.text()).toContain('请输入用户名'))

    wrapper.unmount()
  })

  it('rejects mismatched initialization passwords', async () => {
    const { wrapper } = await mountAuth(InitPage, '/init')

    await wrapper.get('[data-testid="bootstrap-token"] input').setValue('bootstrap-token')
    await wrapper.get('input[autocomplete="username"]').setValue('admin')
    const passwordInputs = wrapper.findAll('input[autocomplete="new-password"]')
    await passwordInputs[0]!.setValue('strong-password-123')
    await passwordInputs[1]!.setValue('strong-password-456')
    await passwordInputs[1]!.trigger('blur')
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(authState.initAdmin).not.toHaveBeenCalled()
    await vi.waitFor(() => expect(wrapper.text()).toContain('两次密码不一致'))

    wrapper.unmount()
  })

  it('renders a protected bootstrap credential input', async () => {
    const { wrapper } = await mountAuth(InitPage, '/init')

    const input = wrapper.find('[data-testid="bootstrap-token"] input')
    expect(input.exists()).toBe(true)
    expect(input.attributes('type')).toBe('password')

    wrapper.unmount()
  })

  it('rejects initialization passwords shorter than 12 characters', async () => {
    const { wrapper } = await mountAuth(InitPage, '/init')
    const bootstrapToken = wrapper.find('[data-testid="bootstrap-token"] input')
    if (bootstrapToken.exists()) await bootstrapToken.setValue('bootstrap-token')

    await wrapper.get('input[autocomplete="username"]').setValue('admin')
    const passwordInputs = wrapper.findAll('input[autocomplete="new-password"]')
    await passwordInputs[0]!.setValue('12345678901')
    await passwordInputs[1]!.setValue('12345678901')
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(authState.initAdmin).not.toHaveBeenCalled()
    await vi.waitFor(() => expect(wrapper.text()).toContain('密码长度至少 12 位'))

    wrapper.unmount()
  })
})

describe('auth page behavior', () => {
  it('keeps login input after a rejected request', async () => {
    authState.login.mockRejectedValueOnce(new Error('invalid credentials'))
    const { wrapper } = await mountAuth(LoginPage, '/login')
    const username = wrapper.get('input[autocomplete="username"]')
    const password = wrapper.get('input[autocomplete="current-password"]')

    await username.setValue('alice')
    await password.setValue('secret1')
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect((username.element as HTMLInputElement).value).toBe('alice')
    expect((password.element as HTMLInputElement).value).toBe('secret1')
    expect(wrapper.get('button[type="submit"]').attributes('aria-busy')).not.toBe('true')

    wrapper.unmount()
  })

  it.each([
    ['/login?redirect=/engine/script', '/engine/script'],
    ['/login', '/']
  ])('routes a successful login from %s to %s', async (entry, expected) => {
    authState.login.mockResolvedValueOnce({ username: 'alice' })
    const { wrapper, router } = await mountAuth(LoginPage, entry)

    await wrapper.get('input[autocomplete="username"]').setValue('alice')
    await wrapper.get('input[autocomplete="current-password"]').setValue('secret1')
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(authState.setLoginStatus).toHaveBeenCalledWith(true)
    expect(authState.setUserInfo).toHaveBeenCalledWith({
      username: 'alice',
      userId: undefined
    })
    expect(router.currentRoute.value.path).toBe(expected)

    wrapper.unmount()
  })

  it('clears auth status and returns to login after initialization', async () => {
    authState.initAdmin.mockResolvedValueOnce(undefined)
    const { wrapper, router } = await mountAuth(InitPage, '/init')
    const bootstrapToken = wrapper.find('[data-testid="bootstrap-token"] input')

    expect(bootstrapToken.exists()).toBe(true)
    await bootstrapToken.setValue('bootstrap-token')

    await wrapper.get('input[autocomplete="username"]').setValue('admin')
    const passwordInputs = wrapper.findAll('input[autocomplete="new-password"]')
    await passwordInputs[0]!.setValue('strong-password-123')
    await passwordInputs[1]!.setValue('strong-password-123')
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(authState.initAdmin).toHaveBeenCalledWith(
      { username: 'admin', password: 'strong-password-123' },
      'bootstrap-token'
    )
    expect(authState.clearAuthStatusCache).toHaveBeenCalledTimes(1)
    expect(router.currentRoute.value.path).toBe('/login')

    wrapper.unmount()
  })

  it('shows a status failure and retries the original target', async () => {
    const { wrapper, router } = await mountAuth(
      LoginPage,
      '/login?redirect=/engine/script&authStatus=unavailable'
    )

    expect(wrapper.get('.auth-status-alert').text()).toContain('认证服务暂时不可用')
    await wrapper.get('button.auth-status-retry').trigger('click')
    await flushPromises()

    expect(authState.clearAuthStatusCache).toHaveBeenCalledTimes(1)
    expect(router.currentRoute.value.path).toBe('/engine/script')
    wrapper.unmount()
  })
})
