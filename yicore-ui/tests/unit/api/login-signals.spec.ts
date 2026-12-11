/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import {
  collectLoginSignals,
  clearLoginSignals,
  getOrCreateLoginId,
  LOGIN_DEVICE_ID_KEY,
  LOGIN_SESSION_ID_KEY
} from '@/api/login-signals'

const DEVICE_ID = '11111111-1111-4111-8111-111111111111'
const SESSION_ID = '22222222-2222-4222-8222-222222222222'

class MemoryStorage implements Storage {
  private readonly values = new Map<string, string>()

  get length() {
    return this.values.size
  }

  clear() {
    this.values.clear()
  }

  getItem(key: string) {
    return this.values.get(key) ?? null
  }

  key(index: number) {
    return [...this.values.keys()][index] ?? null
  }

  removeItem(key: string) {
    this.values.delete(key)
  }

  setItem(key: string, value: string) {
    this.values.set(key, value)
  }
}

beforeEach(() => {
  localStorage.clear()
  sessionStorage.clear()
  vi.restoreAllMocks()
})

afterEach(() => vi.restoreAllMocks())

describe('login signals', () => {
  it('reuses a canonical id already stored for the scope', () => {
    const storage = new MemoryStorage()
    storage.setItem('id', DEVICE_ID)
    const createId = vi.fn(() => SESSION_ID)

    expect(getOrCreateLoginId(storage, 'id', createId)).toBe(DEVICE_ID)
    expect(createId).not.toHaveBeenCalled()
  })

  it('replaces malformed stored data with one canonical id', () => {
    const storage = new MemoryStorage()
    storage.setItem('id', 'not-a-uuid')

    expect(getOrCreateLoginId(storage, 'id', () => DEVICE_ID.toUpperCase())).toBe(DEVICE_ID)
    expect(storage.getItem('id')).toBe(DEVICE_ID)
  })

  it('omits a signal when storage access fails', () => {
    const storage = {
      getItem: () => {
        throw new DOMException('blocked', 'SecurityError')
      }
    } as unknown as Storage

    expect(getOrCreateLoginId(storage, 'id', () => DEVICE_ID)).toBeUndefined()
  })

  it('keeps device and session ids in their respective browser storage', () => {
    const randomUUID = vi
      .spyOn(globalThis.crypto, 'randomUUID')
      .mockReturnValueOnce(DEVICE_ID)
      .mockReturnValueOnce(SESSION_ID)

    expect(collectLoginSignals()).toEqual({
      deviceId: DEVICE_ID,
      sessionId: SESSION_ID
    })
    expect(collectLoginSignals()).toEqual({
      deviceId: DEVICE_ID,
      sessionId: SESSION_ID
    })
    expect(localStorage.getItem(LOGIN_DEVICE_ID_KEY)).toBe(DEVICE_ID)
    expect(sessionStorage.getItem(LOGIN_SESSION_ID_KEY)).toBe(SESSION_ID)
    expect(randomUUID).toHaveBeenCalledTimes(2)
  })

  it('clears the session id even when local storage removal is blocked', () => {
    sessionStorage.setItem(LOGIN_SESSION_ID_KEY, SESSION_ID)
    const removeItem = Storage.prototype.removeItem
    vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(function (this: Storage, key) {
      if (this === localStorage) throw new DOMException('blocked', 'SecurityError')
      removeItem.call(this, key)
    })

    expect(() => clearLoginSignals()).not.toThrow()
    expect(sessionStorage.getItem(LOGIN_SESSION_ID_KEY)).toBeNull()
  })

  it('clears the session id even when the local storage getter is blocked', () => {
    sessionStorage.setItem(LOGIN_SESSION_ID_KEY, SESSION_ID)
    vi.spyOn(window, 'localStorage', 'get').mockImplementation(() => {
      throw new DOMException('blocked', 'SecurityError')
    })

    expect(() => clearLoginSignals()).not.toThrow()
    expect(sessionStorage.getItem(LOGIN_SESSION_ID_KEY)).toBeNull()
  })
})
