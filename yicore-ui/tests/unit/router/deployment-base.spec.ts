/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { afterEach, describe, expect, it, vi } from 'vitest'

vi.mock('@/api/auth', () => ({ fetchAuthStatus: vi.fn().mockResolvedValue({ initialized: true, authenticated: true }) }))
vi.mock('@/layout/AppLayout.vue', () => ({ default: {} }))
vi.mock('@/views/engine/flow/index.vue', () => ({ default: {} }))

afterEach(() => {
  vi.unstubAllEnvs()
  window.history.replaceState({}, '', '/')
})

describe('deployment history base', () => {
  it('strips the deployment prefix while retaining it in navigation hrefs', async () => {
    vi.stubEnv('BASE_URL', '/console/')
    window.history.replaceState({}, '', '/console/engine/flows')
    vi.resetModules()
    const { default: router } = await import('@/router')
    try {
      expect(router.options.history.location).toBe('/engine/flows')
      expect(router.resolve('/login').href).toBe('/console/login')
      expect(router.resolve('/engine/data-operations').href).toBe('/console/engine/data-operations')
    } finally {
      router.options.history.destroy()
    }
  }, 20_000)
})
