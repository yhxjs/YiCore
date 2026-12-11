/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { onBeforeUnmount, onMounted, watch } from 'vue'
import { onBeforeRouteLeave } from 'vue-router'
import { useUserStore } from '@/store/modules/user'

/** Route and browser exits share the same protection; expired sessions must still leave. */
export function useUnsavedChangesGuard(
  hasUnsavedChanges: () => boolean,
  confirmLeave: () => Promise<boolean> | boolean
) {
  const user = useUserStore()
  let sessionEnded = false
  let confirmation: Promise<boolean> | undefined
  let releaseConfirmation: (() => void) | undefined
  watch(() => user.info, info => {
    if (Object.keys(info).length === 0) {
      sessionEnded = true
      releaseConfirmation?.()
    }
  }, { flush: 'sync' })

  const shouldProtect = () => !sessionEnded && hasUnsavedChanges()
  const requestLeave = (confirm: typeof confirmLeave = confirmLeave): Promise<boolean> => {
    if (!shouldProtect()) return Promise.resolve(true)
    confirmation ??= new Promise<boolean>(resolve => {
      releaseConfirmation = () => resolve(true)
      Promise.resolve(confirm()).then(
        allowed => resolve(sessionEnded || allowed),
        () => resolve(sessionEnded)
      )
    }).finally(() => { confirmation = undefined; releaseConfirmation = undefined })
    return confirmation
  }
  const beforeUnload = (event: BeforeUnloadEvent) => {
    if (!shouldProtect()) return
    event.preventDefault()
    event.returnValue = ''
  }
  onBeforeRouteLeave(() => requestLeave())
  onMounted(() => window.addEventListener('beforeunload', beforeUnload))
  onBeforeUnmount(() => window.removeEventListener('beforeunload', beforeUnload))
  return requestLeave
}
