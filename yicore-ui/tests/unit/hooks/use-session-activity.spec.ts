/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { defineComponent } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const auth = vi.hoisted(() => ({ refresh: vi.fn() }))
vi.mock('@/api/auth', () => ({
  refreshSession: auth.refresh,
  clearAuthStatusCache: vi.fn(),
  logout: vi.fn()
}))

import { useSessionActivity } from '@/hooks/core/useSessionActivity'
import { useUserStore } from '@/store/modules/user'

let wrapper: VueWrapper | undefined

beforeEach(() => {
  vi.useFakeTimers()
  vi.setSystemTime(new Date('2026-12-07T00:00:00Z'))
  vi.spyOn(document, 'hidden', 'get').mockReturnValue(false)
  auth.refresh.mockReset().mockResolvedValue(undefined)
})
afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  vi.restoreAllMocks()
  vi.useRealTimers()
})

function setup() {
  const listeners = vi.spyOn(window, 'addEventListener')
  const pinia = createPinia()
  const user = useUserStore(pinia)
  user.setLoginStatus(true)
  wrapper = mount(defineComponent({
    setup() { useSessionActivity(); return () => null }
  }), { global: { plugins: [pinia] } })
  function activity(type = 'pointerdown', isTrusted = true) {
    const listener = listeners.mock.calls.find(([name]) => name === type)?.[1] as EventListener
    expect(listener).toBeTypeOf('function')
    // jsdom 无法产生可信硬件事件；调用已注册的监听器模拟浏览器分发。
    listener({ isTrusted } as Event)
  }
  return { user, activity }
}

describe('active session renewal', () => {
  it('renews for editing and scrolling at most once per five minutes without idle heartbeats', async () => {
    const { activity } = setup()
    await vi.advanceTimersByTimeAsync(10 * 60_000)
    expect(auth.refresh).not.toHaveBeenCalled()
    activity('pointerdown')
    activity('pointermove')
    await flushPromises()
    expect(auth.refresh).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(299_999)
    activity('keydown')
    expect(auth.refresh).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(1)
    activity('input')
    await flushPromises()
    expect(auth.refresh).toHaveBeenCalledTimes(2)
    await vi.advanceTimersByTimeAsync(300_000)
    activity('wheel')
    await flushPromises()
    expect(auth.refresh).toHaveBeenCalledTimes(3)
    await vi.advanceTimersByTimeAsync(24 * 60 * 60_000)
    expect(auth.refresh).toHaveBeenCalledTimes(3)
  })

  it('ignores hidden tabs, synthetic events, focus changes and logged-out sessions', () => {
    const { user, activity } = setup()
    activity('pointerdown', false)
    window.dispatchEvent(new Event('focus'))
    document.dispatchEvent(new Event('visibilitychange'))
    vi.spyOn(document, 'hidden', 'get').mockReturnValue(true)
    activity()
    vi.spyOn(document, 'hidden', 'get').mockReturnValue(false)
    user.setLoginStatus(false)
    activity()
    expect(auth.refresh).not.toHaveBeenCalled()
    user.setLoginStatus(true)
    activity()
    expect(auth.refresh).toHaveBeenCalledTimes(1)
  })

  it('merges pending activity and retries a transient failure only after more activity', async () => {
    let rejectRefresh!: (error: Error) => void
    auth.refresh.mockImplementationOnce(() => new Promise((_resolve, reject) => { rejectRefresh = reject }))
    const { activity } = setup()
    activity()
    await vi.advanceTimersByTimeAsync(300_000)
    activity()
    expect(auth.refresh).toHaveBeenCalledTimes(1)
    rejectRefresh(new Error('service unavailable'))
    await flushPromises()
    activity()
    expect(auth.refresh).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(60_000)
    expect(auth.refresh).toHaveBeenCalledTimes(1)
    activity()
    await flushPromises()
    expect(auth.refresh).toHaveBeenCalledTimes(2)
  })

  it.each(['logout', 'expired'] as const)('aborts on %s and a late response cannot restore login', async reason => {
    let resolveRefresh!: () => void
    auth.refresh.mockImplementationOnce(() => new Promise<void>(resolve => { resolveRefresh = resolve }))
    const { user, activity } = setup()
    activity()
    const signal = auth.refresh.mock.calls[0]![0] as AbortSignal
    if (reason === 'logout') user.loggingOut = true
    else user.expireSession()
    expect(signal.aborted).toBe(true)
    activity()
    expect(auth.refresh).toHaveBeenCalledTimes(1)
    user.expireSession()
    resolveRefresh()
    await flushPromises()
    expect(user.isLogin).toBe(false)
  })

  it('removes listeners and cancels its pending request when leaving the protected layout', () => {
    auth.refresh.mockImplementation(() => new Promise(() => undefined))
    const remove = vi.spyOn(window, 'removeEventListener')
    const { activity } = setup()
    activity()
    const signal = auth.refresh.mock.calls[0]![0] as AbortSignal
    wrapper!.unmount()
    wrapper = undefined
    expect(signal.aborted).toBe(true)
    for (const name of ['pointerdown', 'pointermove', 'keydown', 'wheel', 'input']) {
      expect(remove).toHaveBeenCalledWith(name, expect.any(Function), true)
    }
  })
})
