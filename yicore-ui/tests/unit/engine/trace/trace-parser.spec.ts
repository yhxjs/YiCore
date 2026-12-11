/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { describe, expect, it } from 'vitest'

import {
  TRACE_EVENT_TYPES,
  parseTraceDetail,
  parseTraceSummary
} from '@/utils/engine/trace-parser'

const event = (eventType: string, stepOrder: number) => ({
  id: String(stepOrder),
  execId: '41',
  traceId: 'trace-execution-41',
  stepOrder,
  nodeId: stepOrder <= 2 ? null : `node-${stepOrder}`,
  nodeName: stepOrder <= 2 ? null : `node-${stepOrder}`,
  nodeType: stepOrder <= 2 ? null : 'SCRIPT',
  eventType,
  attempt: eventType.startsWith('ATTEMPT_') ? 2 : 0,
  chainCode: 'orders',
  chainVersion: '7',
  detailJson: '{"fixture":true}',
  success: null,
  errorMsg: null,
  startTime: '2026-08-03 10:00:00',
  endTime: '2026-08-03 10:00:00',
  durationMs: 1,
  contextSnapshot: null
})

const detail = () => ({
  id: '41',
  traceId: 'trace-execution-41',
  chainName: 'Orders',
  chainCode: 'orders',
  chainVersion: '7',
  compiledHash: 'sha256:orders-v7',
  traceStatus: 'COMPLETE',
  lastEventSequence: TRACE_EVENT_TYPES.length,
  executeMode: 'debug',
  graphs: [],
  stepTotal: TRACE_EVENT_TYPES.length,
  hasMore: false,
  success: 1,
  steps: [...TRACE_EVENT_TYPES]
    .reverse()
    .map((eventType, index) => event(eventType, TRACE_EVENT_TYPES.length - index))
})

describe('Execution trace parser', () => {
  it('strictly parses nonnegative category counts and a positive slow threshold', () => {
    const parsed = parseTraceSummary({
      totalCount: 10,
      attentionCount: 4,
      failedCount: 3,
      slowCount: 2,
      abnormalCount: 1,
      slowThresholdMs: 500
    })

    expect(parsed).toEqual({
      totalCount: 10,
      attentionCount: 4,
      failedCount: 3,
      slowCount: 2,
      abnormalCount: 1,
      slowThresholdMs: 500
    })
  })

  it('rejects invalid or incomplete trace summaries', () => {
    const valid = {
      totalCount: 10,
      attentionCount: 4,
      failedCount: 3,
      slowCount: 2,
      abnormalCount: 1,
      slowThresholdMs: 500
    }

    expect(() => parseTraceSummary({ ...valid, totalCount: -1 })).toThrow()
    expect(() => parseTraceSummary({ ...valid, slowCount: 1.5 })).toThrow()
    expect(() => parseTraceSummary({ ...valid, slowThresholdMs: 0 })).toThrow()
    const missing = { ...valid } as Record<string, unknown>
    delete missing.attentionCount
    expect(() => parseTraceSummary(missing)).toThrow()
    expect(() => parseTraceSummary({ ...valid, syntheticCount: 1 })).toThrow()
  })

  it('strictly parses pinned identity and sorts every supported event by sequence', () => {
    const parsed = parseTraceDetail(detail())

    expect(parsed.chainCode).toBe('orders')
    expect(parsed.chainVersion).toBe('7')
    expect(parsed.compiledHash).toBe('sha256:orders-v7')
    expect(parsed.traceStatus).toBe('COMPLETE')
    expect(parsed.lastEventSequence).toBe(TRACE_EVENT_TYPES.length)
    expect(parsed.steps.map(item => item.stepOrder)).toEqual(
      Array.from({ length: TRACE_EVENT_TYPES.length }, (_, index) => index + 1)
    )
    expect(parsed.steps.map(item => item.eventType)).toEqual(TRACE_EVENT_TYPES)
  })

  it('preserves event page totals and the next-page indicator', () => {
    const parsed = parseTraceDetail({
      ...detail(),
      stepTotal: 101,
      hasMore: true,
      steps: [event('CHAIN_STARTED', 1)]
    })

    expect(parsed.stepTotal).toBe(101)
    expect(parsed.hasMore).toBe(true)
  })

  it.each(['graphs', 'stepTotal', 'hasMore'])('rejects trace responses missing %s', (field) => {
    const incomplete: Record<string, unknown> = detail()
    delete incomplete[field]
    expect(() => parseTraceDetail(incomplete)).toThrow()
  })

  it('accepts a null component path for root events and preserves nested component paths', () => {
    const parsed = parseTraceDetail({
      ...detail(),
      steps: [
        { ...event('CHAIN_STARTED', 1), componentPath: null },
        { ...event('NODE_STARTED', 2), componentPath: ['demo_user_sms_polling v1'] },
        { ...event('LOOP_ITERATION_STARTED', 3), componentPath: [] },
        event('NODE_SUCCEEDED', 4)
      ]
    })
    expect(parsed.steps.map(step => step.componentPath)).toEqual([
      null, ['demo_user_sms_polling v1'], [], undefined
    ])
    for (const componentPath of ['invalid', [1], [null]]) {
      expect(() => parseTraceDetail({ ...detail(), steps: [{ ...event('CHAIN_STARTED', 1), componentPath }] })).toThrow()
    }
  })

  it('preserves permission-redacted internal fields without inventing values', () => {
    const parsed = parseTraceDetail({
      ...detail(), compiledHash: null, lastEventSequence: null, steps: [], stepTotal: 0
    })
    expect(parsed.compiledHash).toBeNull()
    expect(parsed.lastEventSequence).toBeNull()
    expect(parsed.graphs).toEqual([])
    expect(parsed.steps).toEqual([])
  })

  it('rejects unknown events, missing snapshot identity and undeclared fields', () => {
    const unknownEvent = detail()
    unknownEvent.steps[0]!.eventType = 'INVENTED_EVENT'
    expect(() => parseTraceDetail(unknownEvent)).toThrow()

    for (const field of ['compiledHash', 'lastEventSequence']) {
      const incomplete = detail() as Record<string, unknown>
      delete incomplete[field]
      expect(() => parseTraceDetail(incomplete)).toThrow()
    }
    expect(() => parseTraceDetail({ ...detail(), compiledHash: '' })).toThrow()
    expect(() => parseTraceDetail({ ...detail(), lastEventSequence: -1 })).toThrow()

    expect(() => parseTraceDetail({ ...detail(), inferredOutcome: true })).toThrow()
  })

  it('rejects numeric identifiers that contradict the JSON contract', () => {
    expect(() => parseTraceDetail({ ...detail(), id: 41 })).toThrow()
    expect(() => parseTraceDetail({
      ...detail(),
      steps: [{ ...detail().steps[0], execId: 41 }]
    })).toThrow()
  })

  it('keeps UNKNOWN and INCOMPLETE states explicit without inventing events', () => {
    for (const traceStatus of ['UNKNOWN', 'INCOMPLETE'] as const) {
      const parsed = parseTraceDetail({
        ...detail(),
        traceStatus,
        success: null,
        lastEventSequence: 0,
        steps: []
      })

      expect(parsed.traceStatus).toBe(traceStatus)
      expect(parsed.success).toBeNull()
      expect(parsed.steps).toEqual([])
    }
  })
})
