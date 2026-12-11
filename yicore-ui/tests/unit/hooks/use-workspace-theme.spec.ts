/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { mount } from '@vue/test-utils'
import { defineComponent } from 'vue'
import { beforeEach, describe, expect, it } from 'vitest'

import {
  THEME_STORAGE_KEY,
  useWorkspaceTheme,
  type ThemeStorage
} from '@/hooks/core/useWorkspaceTheme'

const html = readFileSync(resolve('index.html'), 'utf8')
const source = new DOMParser().parseFromString(html, 'text/html').querySelector('script')!.textContent!

function applyFirstPaintTheme(pathname: string, base = '/') {
  const runScript = new Function('document', 'localStorage', 'location', source.replaceAll('%BASE_URL%', base))
  runScript(document, localStorage, { pathname })
}

function mountThemeHarness(storage?: ThemeStorage | null) {
  return mount(defineComponent({
    setup() {
      return useWorkspaceTheme(storage)
    },
    template: '<button type="button" @click="toggleTheme">{{ theme }}</button>'
  }))
}

describe('useWorkspaceTheme', () => {
  beforeEach(() => {
    localStorage.removeItem(THEME_STORAGE_KEY)
    document.documentElement.classList.remove('dark')
    document.documentElement.style.removeProperty('color-scheme')
  })

  it('defaults to light without consulting the operating-system theme', () => {
    const wrapper = mountThemeHarness()

    expect(wrapper.text()).toBe('light')
    expect(document.documentElement.classList.contains('dark')).toBe(false)
    expect(document.documentElement.style.colorScheme).toBe('light')

    wrapper.unmount()
  })

  it('restores a saved dark theme and removes it when the workspace unmounts', () => {
    localStorage.setItem(THEME_STORAGE_KEY, 'dark')
    const wrapper = mountThemeHarness()

    expect(wrapper.text()).toBe('dark')
    expect(document.documentElement.classList.contains('dark')).toBe(true)
    expect(document.documentElement.style.colorScheme).toBe('dark')

    wrapper.unmount()

    expect(document.documentElement.classList.contains('dark')).toBe(false)
    expect(document.documentElement.style.colorScheme).toBe('')
    expect(localStorage.getItem(THEME_STORAGE_KEY)).toBe('dark')
  })

  it('treats unknown stored values as light and persists manual changes', async () => {
    localStorage.setItem(THEME_STORAGE_KEY, 'system')
    const wrapper = mountThemeHarness()

    expect(wrapper.text()).toBe('light')
    await wrapper.get('button').trigger('click')

    expect(wrapper.text()).toBe('dark')
    expect(document.documentElement.classList.contains('dark')).toBe(true)
    expect(localStorage.getItem(THEME_STORAGE_KEY)).toBe('dark')

    wrapper.unmount()
  })

  it('continues switching when storage access fails', async () => {
    const unavailableStorage: ThemeStorage = {
      getItem: () => {
        throw new DOMException('blocked', 'SecurityError')
      },
      setItem: () => {
        throw new DOMException('blocked', 'SecurityError')
      }
    }
    const wrapper = mountThemeHarness(unavailableStorage)

    expect(wrapper.text()).toBe('light')
    await wrapper.get('button').trigger('click')

    expect(wrapper.text()).toBe('dark')
    expect(document.documentElement.classList.contains('dark')).toBe(true)

    wrapper.unmount()
  })
})

describe('theme before the Vue application mounts', () => {
  beforeEach(() => {
    localStorage.setItem('sys-theme', 'dark')
    document.documentElement.classList.remove('dark')
  })

  it.each(['/login', '/init', '/service-unavailable', '/login/'])('keeps public page %s light without removing the saved preference', pathname => {
    applyFirstPaintTheme(pathname)

    expect(document.documentElement.classList.contains('dark')).toBe(false)
    expect(localStorage.getItem('sys-theme')).toBe('dark')
  })

  it.each(['/engine/flows', '/engine/script', '/'])('restores the saved workspace theme on %s', pathname => {
    applyFirstPaintTheme(pathname)

    expect(document.documentElement.classList.contains('dark')).toBe(true)
  })

  it('uses the configured deployment base when identifying a public page', () => {
    applyFirstPaintTheme('/yicore/login', '/yicore/')
    expect(document.documentElement.classList.contains('dark')).toBe(false)

    applyFirstPaintTheme('/yicore/engine/flows', '/yicore/')
    expect(document.documentElement.classList.contains('dark')).toBe(true)
  })
})
