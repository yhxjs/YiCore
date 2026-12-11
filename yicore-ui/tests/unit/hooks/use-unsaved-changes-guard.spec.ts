/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { mount, type VueWrapper } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { defineComponent, ref } from 'vue'
import { afterEach, describe, expect, it, vi } from 'vitest'

const leave = vi.hoisted(() => ({
  handler: undefined as undefined | ((to: { meta: { public?: boolean } }) => unknown)
}))
vi.mock('vue-router', () => ({
  onBeforeRouteLeave: (handler: typeof leave.handler) => { leave.handler = handler }
}))

import { useUnsavedChangesGuard } from '@/hooks/core/useUnsavedChangesGuard'
import { useUserStore } from '@/store/modules/user'

let wrapper: VueWrapper | undefined
afterEach(() => { wrapper?.unmount(); wrapper = undefined })

function setup(confirm = vi.fn<() => boolean | Promise<boolean>>(() => false)) {
  const dirty = ref(false)
  const pinia = createPinia()
  let requestLeave!: ReturnType<typeof useUnsavedChangesGuard>
  wrapper = mount(defineComponent({
    setup() {
      requestLeave = useUnsavedChangesGuard(() => dirty.value, confirm)
      return () => null
    }
  }), { global: { plugins: [pinia] } })
  return { dirty, confirm, requestLeave, user: useUserStore(pinia) }
}

function browserExitBlocked() {
  const event = new Event('beforeunload', { cancelable: true })
  window.dispatchEvent(event)
  return event.defaultPrevented
}

describe('unsaved authoring route and browser guard', () => {
  it('protects dirty content even before login status is hydrated, and releases clean content', async () => {
    const { dirty, user, confirm } = setup()
    expect(user.isLogin).toBe(false)
    expect(await leave.handler?.({ meta: {} })).toBe(true)
    expect(browserExitBlocked()).toBe(false)
    expect(confirm).not.toHaveBeenCalled()

    dirty.value = true
    expect(await leave.handler?.({ meta: {} })).toBe(false)
    expect(browserExitBlocked()).toBe(true)
    dirty.value = false
    expect(browserExitBlocked()).toBe(false)
  })

  it('shares one pending decision across close and route attempts, then allows a new decision', async () => {
    let decide!: (leave: boolean) => void
    const confirm = vi.fn<() => Promise<boolean>>(() => new Promise(resolve => { decide = resolve }))
    const { dirty, requestLeave } = setup(confirm)
    dirty.value = true
    const close = requestLeave()
    const navigation = leave.handler?.({ meta: {} })
    expect(confirm).toHaveBeenCalledTimes(1)
    decide(false)
    expect(await close).toBe(false)
    expect(await navigation).toBe(false)
    expect(browserExitBlocked()).toBe(true)

    const retry = requestLeave()
    expect(confirm).toHaveBeenCalledTimes(2)
    decide(true)
    expect(await retry).toBe(true)
  })

  it('protects an active session when navigating to a public route', async () => {
    const { dirty, user, confirm } = setup()
    user.setUserInfo({ userId: '1', username: 'alice' })
    user.setLoginStatus(true)
    dirty.value = true
    expect(await leave.handler?.({ meta: { public: true } })).toBe(false)
    expect(confirm).toHaveBeenCalledOnce()
    expect(browserExitBlocked()).toBe(true)
  })

  it('immediately releases an expired session so the login redirect cannot be blocked', async () => {
    const { dirty, user, confirm } = setup()
    user.setUserInfo({ userId: '1', username: 'alice' })
    user.setLoginStatus(true)
    dirty.value = true
    expect(browserExitBlocked()).toBe(true)
    user.expireSession()
    expect(browserExitBlocked()).toBe(false)
    expect(await leave.handler?.({ meta: {} })).toBe(true)
    expect(await leave.handler?.({ meta: { public: true } })).toBe(true)
    expect(confirm).not.toHaveBeenCalled()
  })

  it('removes the browser exit handler when its owner is unmounted', () => {
    const { dirty } = setup()
    dirty.value = true
    expect(browserExitBlocked()).toBe(true)
    wrapper?.unmount()
    wrapper = undefined
    expect(browserExitBlocked()).toBe(false)
  })

  it.each(['accept', 'cancel', 'reject'] as const)('releases a pending confirmation on session expiry before its later %s', async result => {
    let decide!: (allowed: boolean) => void, reject!: (error: Error) => void
    const confirm = vi.fn(() => new Promise<boolean>((resolve, fail) => { decide = resolve; reject = fail }))
    const { dirty, user, requestLeave } = setup(confirm)
    user.setUserInfo({ username: 'alice' }); dirty.value = true
    const pending = requestLeave()
    user.expireSession()
    expect(await pending).toBe(true)
    expect(browserExitBlocked()).toBe(false)
    if (result === 'reject') reject(new Error('dialog closed'))
    else decide(result === 'accept')
    await Promise.resolve()
    expect(await requestLeave()).toBe(true)
    expect(confirm).toHaveBeenCalledOnce()
  })
})
