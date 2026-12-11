/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { computed, onBeforeUnmount, ref } from 'vue'

export const THEME_STORAGE_KEY = 'sys-theme'

export type WorkspaceTheme = 'light' | 'dark'
export type ThemeStorage = Pick<Storage, 'getItem' | 'setItem'>

function resolveStorage(): ThemeStorage | null {
  try {
    return globalThis.localStorage
  } catch {
    return null
  }
}

function readTheme(storage: ThemeStorage | null): WorkspaceTheme {
  try {
    return storage?.getItem(THEME_STORAGE_KEY) === 'dark' ? 'dark' : 'light'
  } catch {
    return 'light'
  }
}

export function useWorkspaceTheme(storage: ThemeStorage | null = resolveStorage()) {
  const theme = ref<WorkspaceTheme>(readTheme(storage))
  const isDark = computed(() => theme.value === 'dark')
  const root = document.documentElement

  function applyTheme(nextTheme: WorkspaceTheme) {
    root.classList.toggle('dark', nextTheme === 'dark')
    root.style.colorScheme = nextTheme
  }

  function setTheme(nextTheme: WorkspaceTheme) {
    theme.value = nextTheme
    applyTheme(nextTheme)
    try {
      storage?.setItem(THEME_STORAGE_KEY, nextTheme)
    } catch {
      // Storage can be unavailable in restricted browser contexts.
    }
  }

  function toggleTheme() {
    setTheme(isDark.value ? 'light' : 'dark')
  }

  applyTheme(theme.value)

  onBeforeUnmount(() => {
    root.classList.remove('dark')
    root.style.removeProperty('color-scheme')
  })

  return { theme, isDark, setTheme, toggleTheme }
}
