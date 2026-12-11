/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { beforeEach, describe, expect, it, vi } from 'vitest'
const http = vi.hoisted(() => ({ post: vi.fn() }))
vi.mock('@/utils/http', () => ({ default: http }))
import { fetchDebugExecute, isDebugOutcomeUnknown } from '@/api/engine/execute'
import { parseBaseResponse, ResponseProtocolError } from '@/types/common/response'

const validResult = {
  traceId: 'trace-1', chainCode: 'slow', executionStatus: 'SUCCEEDED', success: true,
  traceStatus: 'COMPLETE', chainVersion: '1', compiledHash: 'hash',
  durationMs: 10, lastEventSequence: 0, message: 'ok', steps: [], data: { amount: 1 }
}

beforeEach(() => {
  vi.clearAllMocks()
  http.post.mockResolvedValue(validResult)
})

describe('debug execution wait budget', () => {
  it('waits beyond the legal ten-minute chain budget and remains below the proxy budget', async () => {
    await fetchDebugExecute({ chainName: 'slow', traceId: 'trace-1' })
    const call = http.post.mock.calls[0]
    if (!call) throw new Error('debug request was not sent')
    const options = call[0]
    expect(options.timeout).toBeGreaterThan(600_000)
    const nginx = readFileSync(resolve(process.cwd(), '..', 'docker/ui/nginx.conf'), 'utf8')
    const engine = nginx.slice(nginx.indexOf('location ^~ /api/engine/')).split('\n    }')[0] || ''
    const seconds = Number(engine.match(/proxy_read_timeout (\d+)s;/)?.[1])
    expect(seconds * 1000).toBeGreaterThan(options.timeout)
  })

  it('treats absent replies, proxy timeouts and server errors as uncertain outcomes', () => {
    for (const status of [undefined, 408, 500, 502, 504]) {
      expect(isDebugOutcomeUnknown({ isAxiosError: true,
        response: status == null ? undefined : { status } })).toBe(true)
    }
    for (const status of [400, 401, 403, 409, 422]) {
      expect(isDebugOutcomeUnknown({ isAxiosError: true, response: { status } })).toBe(false)
    }
    expect(isDebugOutcomeUnknown(new Error('business envelope rejected'))).toBe(false)
  })

  it('treats an invalid HTTP 200 response envelope as an unknown execution outcome', () => {
    let failure: unknown
    try { parseBaseResponse({ code: '200', data: null }) } catch (error) { failure = error }
    expect(failure).toBeInstanceOf(TypeError)
    expect(isDebugOutcomeUnknown(failure)).toBe(true)
  })

  it.each([
    ['null', null],
    ['empty object', {}],
    ['non-boolean success', { ...validResult, success: 'false' }],
    ['absent traceId', { ...validResult, traceId: undefined }],
    ['different traceId', { ...validResult, traceId: 'another-execution' }],
    ['absent execution status', { ...validResult, executionStatus: undefined }],
    ['unknown execution status', { ...validResult, executionStatus: 'CUSTOM' }],
    ['contradictory outcome', { ...validResult, executionStatus: 'FAILED' }],
    ['different chain', { ...validResult, chainCode: 'other-chain' }],
    ['invalid trace status', { ...validResult, traceStatus: 'CUSTOM' }],
    ['invalid steps', { ...validResult, steps: [{}] }]
  ])('rejects %s as a protocol failure instead of a known business result', async (_name, data) => {
    http.post.mockResolvedValue(parseBaseResponse({ code: 200, data }).data)
    await expect(fetchDebugExecute({ chainName: 'slow', traceId: 'trace-1' }))
      .rejects.toBeInstanceOf(ResponseProtocolError)
  })

  it.each([
    ['SUCCEEDED', true], ['FAILED', false], ['TIMED_OUT', false], ['CANCELLED', false],
    ['HALTED', true], ['HALTED', false]
  ])('accepts an explicit %s outcome with success=%s', async (executionStatus, success) => {
    const result = { ...validResult, executionStatus, success }
    http.post.mockResolvedValue(result)
    await expect(fetchDebugExecute({ chainName: 'slow', traceId: 'trace-1' })).resolves.toEqual(result)
  })
})
