/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { beforeEach, describe, expect, it, vi } from 'vitest'

const state = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
  put: vi.fn(),
  del: vi.fn(),
  downloadBlob: vi.fn()
}))

vi.mock('@/utils/http', () => ({
  default: {
    get: state.get,
    post: state.post,
    put: state.put,
    del: state.del
  }
}))

vi.mock('@/utils/file/download', () => ({ downloadBlob: state.downloadBlob }))

import {
  createInteractionConsumer,
  deleteInteractionKey,
  downloadInteractionDemo,
  fetchInteractionConsumers,
  generateInteractionKey,
  fetchInteractionKeyStatus,
  setInteractionConsumerEnabled,
  type InteractionConsumerRequest
} from '@/api/engine/interaction-config'

beforeEach(() => {
  vi.clearAllMocks()
})

describe('interaction configuration api', () => {
  it('preserves the observed key version and forwards it for conditional deletion', async () => {
    const status = {
      scopeType: 'GLOBAL' as const, scopeRef: 'GLOBAL', cryptoSuite: 'RSA_AES' as const,
      configured: true, masterKeyConfigured: true, keyVersion: '2094135910020898816'
    }
    state.get.mockResolvedValue(status)
    await expect(fetchInteractionKeyStatus(status)).resolves.toEqual(status)
    await deleteInteractionKey({ ...status, expectedKeyVersion: status.keyVersion })
    expect(state.del).toHaveBeenCalledWith({
      url: '/api/engine/interaction-config/keys',
      params: { scopeType: 'GLOBAL', scopeRef: 'GLOBAL', cryptoSuite: 'RSA_AES',
        expectedKeyVersion: status.keyVersion }
    })
  })

  it('parses consumer records and rejects malformed list items', async () => {
    const validConsumer = {
      id: '7',
      revision: 0,
      consumerCode: 'settlement',
      consumerName: '结算平台',
      cryptoSuite: 'RSA_AES',
      callbackOrigin: 'https://callback.example.com',
      environmentCode: 'production',
      consumerPublicKey: 'public-key',
      enable: 1,
      allowedChainCodes: [], ownKeySource: 'GLOBAL'
    }
    state.get.mockResolvedValue({ list: [validConsumer], total: 1, current: 1, size: 10, pages: 1 })

    await expect(fetchInteractionConsumers()).resolves.toMatchObject({
      list: [validConsumer],
      total: 1, current: 1, size: 10, pages: 1
    })

    state.get.mockResolvedValue({
      list: [{ ...validConsumer, consumerCode: 42 }],
      total: 1, current: 1, size: 10, pages: 1
    })
    await expect(fetchInteractionConsumers()).rejects.toThrow('Invalid interaction consumer')
  })

  it('maps consumer list and mutation requests to the backend contract', async () => {
    const signal = new AbortController().signal
    const request: InteractionConsumerRequest = {
      allowedChainCodes: [],
      consumerCode: 'settlement',
      consumerName: '结算平台',
      cryptoSuite: 'RSA_AES',
      callbackOrigin: 'https://callback.example.com',
      environmentCode: 'production',
      consumerPublicKey: 'public-key',
      enable: 1
    }
    state.get.mockResolvedValue({ list: [], total: 0, current: 1, size: 10, pages: 0 })
    state.post.mockResolvedValue({
      id: '7',
      revision: 0,
      consumerCode: 'settlement',
      consumerName: '结算平台',
      cryptoSuite: 'RSA_AES',
      callbackOrigin: 'https://callback.example.com',
      environmentCode: 'production',
      consumerPublicKey: 'public-key',
      enable: 1,
      allowedChainCodes: [], ownKeySource: 'GLOBAL'
    })

    await fetchInteractionConsumers({ current: 1, size: 10, consumerCode: 'settlement' }, signal)
    await createInteractionConsumer(request)
    setInteractionConsumerEnabled('7', 0, 3)

    expect(state.get).toHaveBeenCalledWith({
      url: '/api/engine/interaction-config/consumers',
      params: { current: 1, size: 10, consumerCode: 'settlement' },
      signal
    })
    expect(state.post).toHaveBeenCalledWith({
      url: '/api/engine/interaction-config/consumers',
      data: request
    })
    expect(state.put).toHaveBeenCalledWith({
      url: '/api/engine/interaction-config/consumers/7/enable',
      params: { enable: 0, revision: 3 }
    })
  })

  it('uses explicit key scope and downloads the selected language as a zip', async () => {
    const keyRequest = {
      scopeType: 'CONSUMER' as const,
      scopeRef: 'settlement',
      cryptoSuite: 'SM2_SM4' as const
    }
    const archive = new Blob(['zip'], { type: 'application/zip' })
    state.post.mockResolvedValue({
      scopeType: 'CONSUMER',
      scopeRef: 'settlement',
      cryptoSuite: 'SM2_SM4',
      publicKeyPem: 'public-key',
      privateKeyPem: 'private-key',
      keyFingerprint: 'fingerprint',
      keyVersion: '2094135910020898816'
    })
    state.get.mockResolvedValue(archive)

    await generateInteractionKey(keyRequest)
    deleteInteractionKey(keyRequest)
    await downloadInteractionDemo('7', 'python', 'settlement')

    expect(state.post).toHaveBeenCalledWith({
      url: '/api/engine/interaction-config/keys/generate',
      data: keyRequest
    })
    expect(state.del).toHaveBeenCalledWith({
      url: '/api/engine/interaction-config/keys',
      params: keyRequest
    })
    expect(state.get).toHaveBeenCalledWith({
      url: '/api/engine/interaction-config/consumers/7/demo/python',
      responseType: 'blob'
    })
    expect(state.downloadBlob).toHaveBeenCalledWith(
      archive,
      'yicore-webhook-settlement-python.zip',
      'application/zip'
    )
  })

  it('omits scopeRef for a global key request', async () => {
    state.get.mockResolvedValue({
      scopeType: 'GLOBAL',
      scopeRef: 'GLOBAL',
      cryptoSuite: 'RSA_AES',
      configured: false,
      masterKeyConfigured: true
    })

    await fetchInteractionKeyStatus({ scopeType: 'GLOBAL', cryptoSuite: 'RSA_AES' })

    expect(state.get).toHaveBeenCalledWith({
      url: '/api/engine/interaction-config/keys/status',
      params: { scopeType: 'GLOBAL', cryptoSuite: 'RSA_AES' }
    })
  })

  it('validates every structured interaction response at runtime', async () => {
    const validConsumer = {
      id: '2094135910020898816',
      revision: 0,
      consumerCode: 'settlement',
      consumerName: '结算平台',
      cryptoSuite: 'RSA_AES',
      callbackOrigin: 'https://callback.example.com',
      environmentCode: 'production',
      consumerPublicKey: 'public-key',
      enable: 1,
      allowedChainCodes: [], ownKeySource: 'GLOBAL'
    }
    const keyStatus = {
      scopeType: 'GLOBAL',
      scopeRef: 'GLOBAL',
      cryptoSuite: 'RSA_AES',
      configured: true,
      masterKeyConfigured: true,
      publicKeyPem: 'public-key',
      keyFingerprint: 'fingerprint',
      keyVersion: '2094135910020898816'
    }
    const generated = {
      scopeType: 'GLOBAL',
      scopeRef: 'GLOBAL',
      cryptoSuite: 'RSA_AES',
      publicKeyPem: 'public-key',
      privateKeyPem: 'private-key',
      keyFingerprint: 'fingerprint',
      keyVersion: '2094135910020898816'
    }

    state.get
      .mockResolvedValueOnce(validConsumer)
      .mockResolvedValueOnce([keyStatus])
      .mockResolvedValueOnce(keyStatus)
    state.post
      .mockResolvedValueOnce(validConsumer)
      .mockResolvedValueOnce(generated)
    state.put.mockResolvedValue(validConsumer)

    await expect((await import('@/api/engine/interaction-config'))
      .fetchInteractionConsumer('2094135910020898816')).resolves.toEqual(validConsumer)
    await expect((await import('@/api/engine/interaction-config'))
      .fetchGlobalInteractionKeys()).resolves.toEqual([keyStatus])
    await expect((await import('@/api/engine/interaction-config'))
      .fetchInteractionKeyStatus({
        scopeType: 'GLOBAL', scopeRef: 'GLOBAL', cryptoSuite: 'RSA_AES'
      })).resolves.toEqual(keyStatus)
    await expect(createInteractionConsumer({
      allowedChainCodes: [],
      consumerCode: 'settlement',
      consumerName: '结算平台',
      cryptoSuite: 'RSA_AES',
      callbackOrigin: 'https://callback.example.com',
      environmentCode: 'production',
      consumerPublicKey: 'public-key',
      enable: 1
    })).resolves.toEqual(validConsumer)

    state.get.mockResolvedValue({ ...validConsumer, consumerCode: 42 })
    await expect((await import('@/api/engine/interaction-config'))
      .fetchInteractionConsumer('7')).rejects.toThrow('Invalid interaction consumer')

    state.get.mockResolvedValue({ ...validConsumer, id: 7 })
    await expect((await import('@/api/engine/interaction-config'))
      .fetchInteractionConsumer('7')).rejects.toThrow('Invalid interaction consumer')
  })
})
