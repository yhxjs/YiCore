/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { existsSync, readFileSync } from 'node:fs'
import { resolve } from 'node:path'

import { mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { nextTick } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import AppLayout from '@/layout/AppLayout.vue'
import { testSession } from '../fixtures/session'

const layoutState = vi.hoisted(() => ({ mobile: false, logout: vi.fn(), logoutError: '', loggingOut: false }))

beforeEach(() => {
  layoutState.logoutError = ''
  layoutState.loggingOut = false
  localStorage.removeItem('sys-theme')
  document.documentElement.classList.remove('dark')
  document.documentElement.style.removeProperty('color-scheme')
})

vi.mock('@vueuse/core', async () => {
  const vue = await vi.importActual<typeof import('vue')>('vue')
  return {
    useMediaQuery: () => vue.computed(() => layoutState.mobile)
  }
})

vi.mock('@/store/modules/user', () => ({
  useUserStore: () => ({
    info: { username: 'alice' },
    logoutError: layoutState.logoutError,
    loggingOut: layoutState.loggingOut,
    logOut: layoutState.logout,
    session: testSession(),
    hasPermission: (permission: string) => testSession().permissions.includes(permission),
    loadSession: vi.fn().mockResolvedValue(testSession())
  })
}))

async function mountLayout(path = '/engine/flows') {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/engine/flows', meta: { title: '规则流程' }, component: { template: '<div>chains</div>' } },
      { path: '/engine/script', meta: { title: '脚本开发' }, component: { template: '<div>scripts</div>' } },
      {
        path: '/engine/interaction-config',
        meta: { title: '业务接入' },
        component: { template: '<div>interaction config</div>' }
      }
    ]
  })
  await router.push(path)
  await router.isReady()

  const wrapper = mount(AppLayout, {
    attachTo: document.body,
    global: {
      plugins: [router, ElementPlus]
    }
  })

  return { wrapper, router }
}

describe('application entry document', () => {
  it('declares Chinese content and YiCore metadata with an absolute favicon URL', () => {
    const html = readFileSync(resolve(process.cwd(), 'index.html'), 'utf8')
    const document = new DOMParser().parseFromString(html, 'text/html')

    expect(document.documentElement.lang).toBe('zh-CN')
    expect(document.querySelector('meta[name="description"]')?.getAttribute('content'))
      .toContain('YiCore')
    expect(document.querySelector('link[rel="icon"]')?.getAttribute('href')).toBe('/favicon.svg')
    expect(existsSync(resolve(process.cwd(), 'public/favicon.svg'))).toBe(true)
  })

})

describe('AppLayout brand navigation', () => {
  it('uses a focusable named link back to the chain workspace', async () => {
    layoutState.mobile = false
    const { wrapper } = await mountLayout()
    const brand = wrapper.get('.brand')

    expect(brand.element.tagName).toBe('A')
    expect(brand.attributes('href')).toBe('/engine/flows')
    expect(brand.attributes('aria-label')).toBe('奕枢 YiCore，返回工作台')
    const mark = brand.get('img.brand-mark')
    expect(mark.attributes('src')).toBe('/yicore-mark.png')
    expect(mark.attributes('alt')).toBe('')
    expect(mark.attributes('aria-hidden')).toBe('true')

    ;(brand.element as HTMLElement).focus()
    expect(document.activeElement).toBe(brand.element)
    wrapper.unmount()
  })

  it('exposes interaction configuration in application navigation', async () => {
    layoutState.mobile = false
    const { wrapper, router } = await mountLayout('/engine/interaction-config')

    const menuItem = wrapper.findAll('.el-menu-item')
      .find(item => item.text().includes('业务接入'))
    expect(menuItem).toBeDefined()
    expect(menuItem?.classes()).toContain('is-active')
    expect(wrapper.get('.page-title').text()).toBe('业务接入')
    expect(router.currentRoute.value.path).toBe('/engine/interaction-config')

    wrapper.unmount()
  })
})

describe('AppLayout responsive shell', () => {
  it('shows a persistent logout failure and an explicit retry action', async () => {
    layoutState.logoutError = '退出失败，会话可能仍有效，请重试退出'
    layoutState.logout.mockClear()
    const { wrapper } = await mountLayout()
    const alert = wrapper.get('[data-testid="logout-failure"]')
    expect(alert.attributes('role')).toBe('alert')
    expect(alert.text()).toContain('会话可能仍有效')
    await alert.get('button').trigger('click')
    expect(layoutState.logout).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('disables retry while logout is awaiting confirmation', async () => {
    layoutState.logoutError = '退出失败，会话可能仍有效，请重试退出'
    layoutState.loggingOut = true
    const { wrapper } = await mountLayout()
    expect(wrapper.get('[data-testid="logout-failure"] button').attributes('disabled')).toBeDefined()
    wrapper.unmount()
  })
  it('uses a named icon control and exposes the current page', async () => {
    layoutState.mobile = false
    const { wrapper } = await mountLayout()

    expect(wrapper.find('[data-testid="app-sidebar"]').exists()).toBe(true)
    expect(wrapper.get('[aria-label="收起侧栏"]').element.tagName).toBe('BUTTON')
    expect(wrapper.get('.page-title').text()).toBe('规则流程')

    wrapper.unmount()
  })

  it('toggles the authenticated workspace theme and exposes the next action', async () => {
    layoutState.mobile = false
    const { wrapper } = await mountLayout()

    const darkToggle = wrapper.get('[aria-label="切换为暗色模式"]')
    expect(document.documentElement.classList.contains('dark')).toBe(false)

    await darkToggle.trigger('click')
    await nextTick()

    expect(wrapper.find('[aria-label="切换为浅色模式"]').exists()).toBe(true)
    expect(document.documentElement.classList.contains('dark')).toBe(true)
    expect(localStorage.getItem('sys-theme')).toBe('dark')

    wrapper.unmount()
    expect(document.documentElement.classList.contains('dark')).toBe(false)
  })

  it('restores the saved theme only while the authenticated layout is mounted', async () => {
    localStorage.setItem('sys-theme', 'dark')
    const { wrapper } = await mountLayout()

    expect(wrapper.find('[aria-label="切换为浅色模式"]').exists()).toBe(true)
    expect(document.documentElement.classList.contains('dark')).toBe(true)

    wrapper.unmount()

    expect(document.documentElement.classList.contains('dark')).toBe(false)
    expect(localStorage.getItem('sys-theme')).toBe('dark')
  })

  it('exposes and reverses the explicit desktop collapsed state', async () => {
    layoutState.mobile = false
    const { wrapper } = await mountLayout()

    const sidebar = wrapper.get('[data-testid="app-sidebar"]')
    const toggle = wrapper.get('[aria-label="收起侧栏"]')
    expect(toggle.attributes('aria-expanded')).toBe('true')

    await toggle.trigger('click')
    await nextTick()
    expect(sidebar.classes()).toContain('is-collapsed')
    expect(sidebar.attributes('style')).toContain('width: 64px')
    expect(wrapper.find('.brand-name').exists()).toBe(false)
    expect(wrapper.get('[aria-label="展开侧栏"]').attributes('aria-expanded')).toBe('false')

    await wrapper.get('[aria-label="展开侧栏"]').trigger('click')
    await nextTick()
    expect(sidebar.classes()).not.toContain('is-collapsed')
    expect(sidebar.attributes('style')).toContain('width: 220px')
    expect(wrapper.get('.brand-name').text()).toBe('奕枢 YiCore')

    wrapper.unmount()
  })

  it('opens the navigation as a mobile drawer and closes it after navigation', async () => {
    layoutState.mobile = true
    const { wrapper, router } = await mountLayout()

    await wrapper.get('[aria-label="打开导航"]').trigger('click')
    expect(wrapper.get('[data-testid="app-sidebar"]').classes()).toContain('is-open')

    await wrapper.get('.app-aside-mask').trigger('click')
    await nextTick()
    expect(document.activeElement).toBe(wrapper.get('[aria-label="打开导航"]').element)

    await wrapper.get('[aria-label="打开导航"]').trigger('click')

    await router.push('/engine/script')
    await nextTick()
    expect(wrapper.get('[data-testid="app-sidebar"]').classes()).not.toContain('is-open')

    wrapper.unmount()
  })

  it('keeps logout wired to the existing store action', async () => {
    layoutState.mobile = false
    layoutState.logout.mockClear()
    const { wrapper } = await mountLayout()

    wrapper.getComponent({ name: 'ElDropdown' }).vm.$emit('command', 'logout')
    expect(layoutState.logout).toHaveBeenCalledTimes(1)

    wrapper.unmount()
  })
})
