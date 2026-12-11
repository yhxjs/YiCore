/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { beforeEach, describe, expect, expectTypeOf, it, vi } from 'vitest'

const state = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
  put: vi.fn(),
  del: vi.fn()
}))

vi.mock('@/utils/http', () => ({
  default: {
    get: state.get,
    post: state.post,
    put: state.put,
    del: state.del
  }
}))

import {
  fetchAddScript,
  fetchPublishScript,
  fetchScriptList,
  fetchUpdateScript,
  fetchValidateScript,
  type ScriptValidationReceipt,
  type YcScriptDTO,
  type YcScriptVO
} from '@/api/engine/script'

const script: YcScriptDTO = {
  id: '2094135910020898816',
  scriptCode: 'orders-check',
  scriptName: '订单校验',
  language: 'groovy',
  scriptData: 'return true',
  version: 3
}

const validation = {
  id: '2094135910020898816',
  versionNo: 3,
  sourceHash: 'sha256:orders'
}

const scriptView: YcScriptVO = {
  ...script,
  draftVersionNo: 3,
  publishStatus: 'READY_TO_PUBLISH'
}

const receipt: ScriptValidationReceipt = {
  versionNo: 3,
  sourceHash: 'sha256:orders',
  success: true,
  errorCode: null,
  message: null,
  validatedAt: '2026-09-02T10:00:00Z'
}

beforeEach(() => {
  vi.clearAllMocks()
})

describe('script api contract', () => {
  it('requires the persisted validation identity and advertises backend response types', () => {
    expectTypeOf(fetchAddScript(script)).toEqualTypeOf<Promise<YcScriptVO>>()
    expectTypeOf(fetchUpdateScript(script)).toEqualTypeOf<Promise<YcScriptVO>>()
    expectTypeOf(fetchValidateScript(validation))
      .toEqualTypeOf<Promise<ScriptValidationReceipt>>()
    expectTypeOf(fetchPublishScript(validation)).toEqualTypeOf<Promise<YcScriptVO>>()
  })

  it('keeps authoring, validation, and publish requests aligned with the server paths', async () => {
    state.post.mockResolvedValueOnce(scriptView)
      .mockResolvedValueOnce(receipt)
      .mockResolvedValueOnce(scriptView)
    state.put.mockResolvedValue(scriptView)

    await expect(fetchAddScript(script)).resolves.toEqual(scriptView)
    await expect(fetchUpdateScript(script)).resolves.toEqual(scriptView)
    await expect(fetchValidateScript(validation)).resolves.toEqual(receipt)
    await expect(fetchPublishScript(validation)).resolves.toEqual(scriptView)

    expect(state.post).toHaveBeenNthCalledWith(1, {
      url: '/api/engine/script/authoring',
      data: script
    })
    expect(state.put).toHaveBeenCalledWith({
      url: '/api/engine/script/authoring/2094135910020898816',
      params: { optimisticVersion: 3 },
      data: script
    })
    expect(state.post).toHaveBeenNthCalledWith(2, {
      url: '/api/engine/script/2094135910020898816/validate',

      timeout: 120_000,
      data: validation
    })
    expect(state.post).toHaveBeenNthCalledWith(3, {
      url: '/api/engine/script/2094135910020898816/publish',
      data: validation
    })
  })
})

describe('script list api', () => {
  it('parses script list items field by field and drops unknown fields', async () => {
    state.get.mockResolvedValue({
      list: [{
        id: '2094135910020898816',
        scriptCode: 'orders-check',
        enable: 1,
        draftVersionNo: 3,
        publishStatus: 'DRAFT_ONLY',
        publishedVersionNo: null,
        unknownExtra: 'dropped'
      }],
      total: 1, current: 1, size: 10, pages: 1
    })

    await expect(fetchScriptList()).resolves.toEqual({
      list: [{
        id: '2094135910020898816',
        scriptCode: 'orders-check',
        enable: 1,
        draftVersionNo: 3,
        publishStatus: 'DRAFT_ONLY'
      }],
      total: 1, current: 1, size: 10, pages: 1
    })
  })

  it.each([{ enable: '1' }, { draftVersionNo: '3' }, { publishStatus: 'CUSTOM' }])(
    'rejects script list items with invalid field types: %j', async invalid => {
      state.get.mockResolvedValue({
        list: [{ id: '2094135910020898816', scriptCode: 'orders-check', publishStatus: 'DRAFT_ONLY', ...invalid }],
        total: 1, current: 1, size: 10, pages: 1
      })

      await expect(fetchScriptList()).rejects.toThrow('Invalid script list item')
    }
  )
})
