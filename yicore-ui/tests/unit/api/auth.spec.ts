/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { beforeEach, describe, expect, it, vi } from 'vitest'

const state = vi.hoisted(() => ({
  post: vi.fn(),
  signals: {
    deviceId: '11111111-1111-4111-8111-111111111111',
    sessionId: '22222222-2222-4222-8222-222222222222'
  }
}))

vi.mock('@/utils/http', () => ({
  default: {
    get: vi.fn(),
    post: state.post
  }
}))

vi.mock('@/api/login-signals', () => ({
  collectLoginSignals: () => state.signals
}))

import { initAdmin, login, logout } from '@/api/auth'

beforeEach(() => {
  vi.clearAllMocks()
  state.post.mockResolvedValue({ username: 'admin', userId: '1', mustChangePassword: false })
})

describe('auth api', () => {
  it('forwards cancellation for logout without changing the cookie contract', async () => {
    const controller = new AbortController()
    await logout(controller.signal)
    expect(state.post).toHaveBeenCalledWith({ url: '/api/auth/logout', signal: controller.signal })
  })
  it('adds browser signals to login requests without requesting an api token', async () => {
    const credential = { username: 'admin', password: 'secret' }

    await login(credential)

    expect(state.post).toHaveBeenCalledWith({
      url: '/api/auth/login',
      data: { ...credential, ...state.signals }
    })
  })

  it('sends the bootstrap token only as an initialization header', () => {
    const credential = { username: 'admin', password: 'strong-password-123' }

    initAdmin(credential, 'bootstrap-token')

    expect(state.post).toHaveBeenCalledWith({
      url: '/api/auth/init',
      data: credential,
      headers: { 'X-Bootstrap-Token': 'bootstrap-token' }
    })
  })
})
