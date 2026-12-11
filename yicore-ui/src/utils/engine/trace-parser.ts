/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { z } from 'zod'

import type { TraceGraphDocument, YcTraceDetailVO, YcTraceSummaryVO } from '@/api/engine/trace'

export const TRACE_EVENT_TYPES = [
  'CHAIN_STARTED',
  'CHAIN_FINISHED',
  'NODE_STARTED',
  'NODE_SUCCEEDED',
  'NODE_FAILED',
  'NODE_INPUT',
  'NODE_OUTPUT',
  'DECISION_EVALUATED',
  'ATTEMPT_STARTED',
  'ATTEMPT_FINISHED',
  'BRANCH_STARTED',
  'BRANCH_FINISHED',
  'LOOP_ITERATION_STARTED',
  'LOOP_ITERATION_FINISHED',
  'SCRIPT_PROCESS_STARTED',
  'SCRIPT_PROCESS_FINISHED',
  'CONTEXT_PATCH_APPLIED'
] as const

export const TRACE_STATUSES = ['RUNNING', 'COMPLETE', 'INCOMPLETE', 'UNKNOWN'] as const

const nullableText = z.string().nullable().optional()
const nullableInteger = z.number().int().nullable().optional()
const nullableId = z.string().min(1).nullable().optional()
const nullableSuccess = z.union([z.literal(0), z.literal(1)]).nullable().optional()

export const traceEventSchema = z.strictObject({
  id: nullableId,
  execId: nullableId,
  traceId: z.string().min(1),
  stepOrder: z.number().int().positive(),
  nodeId: nullableText,
  runtimeNodeId: nullableText,
  nodeName: nullableText,
  nodeType: nullableText,
  eventType: z.enum(TRACE_EVENT_TYPES),
  attempt: z.number().int().nonnegative(),
  chainCode: z.string().min(1),
  chainVersion: z.string().min(1),
  detailJson: z.string(),
  componentPath: z.array(z.string()).nullish(),
  success: nullableSuccess,
  errorMsg: nullableText,
  startTime: nullableText,
  endTime: nullableText,
  durationMs: nullableInteger,
  contextSnapshot: nullableText
})

const graphDocumentSchema: z.ZodType<TraceGraphDocument> = z.lazy(() => z.strictObject({
  nodes: z.array(z.strictObject({
    id: z.string(), name: z.string(),
    kind: z.enum(['START', 'END', 'MAP', 'COMPONENT', 'DATA', 'IF', 'JUMP', 'COLLECTION', 'ATOMIC', 'SCRIPT', 'FOR', 'WHILE', 'ITERATOR', 'SWITCH', 'BREAK', 'HALT']),
    x: z.number(), y: z.number(), runtimeNodeId: nullableText, callNodeId: nullableText,
    body: graphDocumentSchema.nullish(),
    inputData: z.array(z.strictObject({ runtimeNodeId: z.string(), eventType: z.enum(TRACE_EVENT_TYPES), field: z.string() })),
    outputData: z.array(z.strictObject({ runtimeNodeId: z.string(), eventType: z.enum(TRACE_EVENT_TYPES), field: z.string() }))
  })),
  edges: z.array(z.strictObject({
    id: z.string(), source: z.string(), target: z.string(), port: nullableText, runtimeNodeId: nullableText
  }))
}))

const traceDetailSchema = z.strictObject({
  id: nullableId,
  traceId: z.string().min(1),
  chainName: nullableText,
  chainCode: z.string().min(1),
  chainVersion: z.string().min(1),
  compiledHash: z.string().min(1).nullable(),
  traceStatus: z.enum(TRACE_STATUSES),
  lastEventSequence: z.number().int().nonnegative().nullable(),
  executeMode: nullableText,
  requestId: nullableText,
  operatorId: nullableText,
  operatorName: nullableText,
  requestJson: nullableText,
  responseJson: nullableText,
  success: nullableSuccess,
  errorMsg: nullableText,
  durationMs: nullableInteger,
  startTime: nullableText,
  endTime: nullableText,
  createTime: nullableText,
  errorStack: nullableText,
  steps: z.array(traceEventSchema),
  graphs: z.array(z.strictObject({ chainCode: z.string(), chainVersion: z.string(), document: graphDocumentSchema })),
  stepTotal: z.number().int().nonnegative(),
  hasMore: z.boolean()
})

const traceSummarySchema = z.strictObject({
  totalCount: z.number().int().nonnegative(),
  attentionCount: z.number().int().nonnegative(),
  failedCount: z.number().int().nonnegative(),
  slowCount: z.number().int().nonnegative(),
  abnormalCount: z.number().int().nonnegative(),
  slowThresholdMs: z.number().int().positive()
})

export function parseTraceDetail(value: unknown): YcTraceDetailVO {
  const parsed = traceDetailSchema.parse(value)
  return {
    ...parsed,
    steps: [...parsed.steps].sort((left, right) => left.stepOrder - right.stepOrder)
  }
}

export function parseTraceSummary(value: unknown): YcTraceSummaryVO {
  return traceSummarySchema.parse(value)
}
