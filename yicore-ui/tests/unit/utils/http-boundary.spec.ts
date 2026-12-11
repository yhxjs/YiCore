/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { parsePageResult, parseResponseRecord } from '@/types/common/response'
import axios from 'axios'
import { ElMessage } from 'element-plus'
import { describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useUserStore } from '@/store/modules/user'

import request, {
  resolveApiUrl,
  unwrapResponseData
} from '@/utils/http'

describe('HTTP response boundary', () => {
  it('clears a confirmed expired session without recursively calling logout', async () => {
    setActivePinia(createPinia())
    const user = useUserStore()
    user.setLoginStatus(true)
    user.setUserInfo({ username: 'alice' })
    window.history.replaceState({}, '', '/login')
    const logout = vi.spyOn(user, 'logOut').mockResolvedValue(false)
    const message = vi.spyOn(ElMessage, 'error').mockImplementation(() => undefined as never)
    try {
      await expect(request.get({
        url: '/api/engine/flows/list',
        adapter: async config => ({ data: { code: 401, msg: 'revoked', data: null }, status: 200, statusText: 'OK', config, headers: {} })
      })).rejects.toThrow('revoked')
      expect(logout).not.toHaveBeenCalled()
      expect(user.isLogin).toBe(false)
      expect(user.info).toEqual({})
    } finally {
      logout.mockRestore()
      message.mockRestore()
    }
  })
  it('rejects canceled requests without displaying an error', async () => {
    const error = new axios.CanceledError('canceled')
    const message = vi.spyOn(ElMessage, 'error').mockImplementation(() => undefined as never)
    try {
      await expect(request.get({
        url: '/api/engine/data-operations/2',
        adapter: async () => { throw error }
      })).rejects.toBe(error)
      expect(message).not.toHaveBeenCalled()
    } finally {
      message.mockRestore()
    }
  })

  it('continues displaying genuine request failures', async () => {
    const error = new Error('network unavailable')
    const message = vi.spyOn(ElMessage, 'error').mockImplementation(() => undefined as never)
    try {
      await expect(request.get({
        url: '/api/engine/data-operations/2',
        adapter: async () => { throw error }
      })).rejects.toBe(error)
      expect(message).toHaveBeenCalledWith('network unavailable')
    } finally {
      message.mockRestore()
    }
  })

  it('unwraps a structurally valid response envelope', () => {
    expect(unwrapResponseData({ code: 200, msg: 'ok', data: { id: 1 } })).toEqual({ id: 1 })
    expect(unwrapResponseData({ code: 200, data: null })).toBeNull()
  })

  it.each([
    [{ code: 503, msg: 'storage unavailable', data: null }, 'storage unavailable'],
    [{ code: 503, message: 'old error alias', data: null }, 'Request failed with status code 503']
  ])('uses the current message field for HTTP failures: %j', async (data, expected) => {
    const error = Object.assign(new Error('Request failed with status code 503'), {
      response: { status: 503, data }
    })
    const message = vi.spyOn(ElMessage, 'error').mockImplementation(() => undefined as never)
    try {
      await expect(request.get({
        url: '/api/engine/flows',
        adapter: async () => { throw error }
      })).rejects.toBe(error)
      expect(message).toHaveBeenCalledWith(expected)
    } finally {
      message.mockRestore()
    }
  })

  it.each([
    null,
    [],
    { data: {} },
    { code: '200', data: {} },
    { code: 200 },
    { code: 200, msg: 1, data: {} },
    { code: 200, message: {}, data: {} },
    { code: 200, message: 'old alias', data: {} },
    { code: 500, msg: 'current error', message: 'old error', data: null }
  ])('rejects a malformed response envelope: %j', (value) => {
    expect(() => unwrapResponseData(value)).toThrow('Invalid API response envelope')
  })

  it.each([
    ['', '/api/engine/flows/1', '/api/engine/flows/1'],
    ['', 'api/engine/flows/1', '/api/engine/flows/1'],
    ['https://api.example.test', '/api/engine/flows/1', 'https://api.example.test/api/engine/flows/1'],
    ['https://api.example.test/', '/api/engine/flows/1', 'https://api.example.test/api/engine/flows/1'],
    ['https://api.example.test/', 'api/engine/flows/1', 'https://api.example.test/api/engine/flows/1']
  ])('resolves API URL from base %j and path %j', (base, path, expected) => {
    expect(resolveApiUrl(path, base)).toBe(expected)
  })

  it('uses the session cookie without a browser bearer token', async () => {
    await request.get({ url: '/api/engine/flows', adapter: async config => {
      expect(config.withCredentials).toBe(true)
      expect(config.headers.get('Authorization')).toBeUndefined()
      return { data: { code: 200, data: [] }, status: 200, statusText: 'OK', config, headers: {} }
    } })
  })
})

describe('PageResult boundary', () => {
  it('parses a valid page and preserves typed items through the item parser', () => {
    const result = parsePageResult(
      { list: [{ id: 1 }], total: 1, current: 1, size: 20, pages: 1 },
      (item) => {
        if (item == null || typeof item !== 'object' || !('id' in item)
            || typeof item.id !== 'number') {
          throw new TypeError('Invalid row')
        }
        return { id: item.id }
      }
    )

    expect(result).toEqual({ list: [{ id: 1 }], total: 1, current: 1, size: 20, pages: 1 })
  })

  it.each([
    null,
    {},
    { list: null, total: 0, current: 1, size: 20, pages: 0 },
    { list: [], total: 0, size: 20, pages: 0 },
    { list: [], total: 0, current: 1, pages: 0 },
    { list: [], total: 0, current: 1, size: 20 },
    { list: [], total: '0', current: 1, size: 20, pages: 0 },
    { list: [], total: Number.NaN, current: 1, size: 20, pages: 0 },
    { list: [], total: 0, size: 20, pages: 0, current: '1' },
    { list: [], total: 0, current: 1, size: null, pages: 0 },
    { list: [], total: 0, current: 1, size: 20, pages: Number.POSITIVE_INFINITY }
  ])('rejects a malformed page result: %j', (value) => {
    expect(() => parsePageResult(value, item => item)).toThrow('Invalid page result')
  })

  it('lets an API reject malformed page items before they reach the UI', () => {
    expect(() => parsePageResult(
      { list: [null], total: 1, current: 1, size: 20, pages: 1 },
      item => parseResponseRecord(item, 'page item')
    )).toThrow('Invalid page item')
  })
})
