/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { onMounted, onUnmounted, watch } from 'vue'
import { refreshSession } from '@/api/auth'
import { useUserStore } from '@/store/modules/user'

const REFRESH_INTERVAL_MS = 5 * 60_000
const RETRY_INTERVAL_MS = 60_000
const ACTIVITY_EVENTS = ['pointerdown', 'pointermove', 'keydown', 'wheel', 'input'] as const

/** 真实操作驱动续期；权限轮询、后台标签页和单纯等待不会保活。 */
export function useSessionActivity() {
  const user = useUserStore()
  let nextRefreshAt = 0
  let pending: AbortController | undefined

  function stopRequest() {
    pending?.abort()
    pending = undefined
    nextRefreshAt = 0
  }

  async function onActivity(event: Event) {
    if (!event.isTrusted || document.hidden || !user.isLogin || user.loggingOut
      || pending || Date.now() < nextRefreshAt) return
    const controller = new AbortController()
    pending = controller
    nextRefreshAt = Date.now() + REFRESH_INTERVAL_MS
    try {
      await refreshSession(controller.signal)
    } catch {
      // 401 交给 HTTP 层统一退出；临时故障只在后续真实操作时重试。
      if (!controller.signal.aborted) nextRefreshAt = Date.now() + RETRY_INTERVAL_MS
    } finally {
      if (pending === controller) pending = undefined
    }
  }

  watch(() => [user.isLogin, user.loggingOut], () => {
    if (!user.isLogin || user.loggingOut) stopRequest()
  }, { flush: 'sync' })

  onMounted(() => {
    for (const type of ACTIVITY_EVENTS) {
      window.addEventListener(type, onActivity, { capture: true, passive: true })
    }
  })
  onUnmounted(() => {
    for (const type of ACTIVITY_EVENTS) window.removeEventListener(type, onActivity, true)
    stopRequest()
  })
}
