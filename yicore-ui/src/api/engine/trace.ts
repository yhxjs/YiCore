/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import request from '@/utils/http'
import type { FlowNodeKind } from '@/types/engine/business-flow'
import { parsePageResult, parseResponseRecord } from '@/types/common/response'
import {
  parseTraceDetail,
  parseTraceSummary,
  type TRACE_EVENT_TYPES,
  type TRACE_STATUSES
} from '@/utils/engine/trace-parser'

export type TraceEventType = (typeof TRACE_EVENT_TYPES)[number]
export type TraceStatus = (typeof TRACE_STATUSES)[number]
export type TraceAttentionType = 'ATTENTION' | 'FAILED' | 'SLOW' | 'TRACE_ABNORMAL'
export type TraceSortMode = 'RECENT' | 'RISK'

export interface YcExecStepVO {
  id?: string | null
  execId?: string | null
  traceId: string
  stepOrder: number
  nodeId?: string | null
  runtimeNodeId?: string | null
  nodeName?: string | null
  nodeType?: string | null
  eventType: TraceEventType
  attempt: number
  chainCode: string
  chainVersion: string
  detailJson: string
  componentPath?: string[] | null
  success?: 0 | 1 | null
  errorMsg?: string | null
  startTime?: string | null
  endTime?: string | null
  durationMs?: number | null
  contextSnapshot?: string | null
}

export interface YcExecLogVO {
  id?: string | null
  traceId?: string | null
  chainName?: string | null
  chainVersion?: string | null
  compiledHash?: string | null
  traceStatus?: TraceStatus | null
  lastEventSequence?: number | null
  executeMode?: string | null
  requestId?: string | null
  operatorId?: string | null
  operatorName?: string | null
  requestJson?: string | null
  responseJson?: string | null
  success?: 0 | 1 | null
  errorMsg?: string | null
  durationMs?: number | null
  startTime?: string | null
  endTime?: string | null
  createTime?: string | null
}

export interface TraceGraphNode {
  id: string
  name: string
  kind: FlowNodeKind
  x: number
  y: number
  runtimeNodeId?: string | null
  callNodeId?: string | null
  body?: TraceGraphDocument | null
  inputData: TraceDataRef[]
  outputData: TraceDataRef[]
}
export interface TraceDataRef { runtimeNodeId: string; eventType: TraceEventType; field: string }
export interface TraceGraphDocument {
  nodes: TraceGraphNode[]
  edges: { id: string; source: string; target: string; port?: string | null; runtimeNodeId?: string | null }[]
}
export interface TraceGraph {
  chainCode: string
  chainVersion: string
  document: TraceGraphDocument
}

export interface YcTraceDetailVO extends YcExecLogVO {
  traceId: string
  chainCode: string
  chainVersion: string
  compiledHash: string | null
  traceStatus: TraceStatus
  lastEventSequence: number | null
  errorStack?: string | null
  steps: YcExecStepVO[]
  graphs: TraceGraph[]
  stepTotal: number
  hasMore: boolean
}

export interface YcTraceQueryDTO {
  current?: number
  size?: number
  traceId?: string
  chainName?: string
  success?: number
  attentionType?: TraceAttentionType
  sortMode?: TraceSortMode
  operatorName?: string
  startTimeFrom?: string
  startTimeTo?: string
}

export interface YcTraceSummaryQueryDTO {
  traceId?: string
  chainName?: string
  operatorName?: string
  startTimeFrom?: string
  startTimeTo?: string
}

export interface YcTraceSummaryVO {
  totalCount: number
  attentionCount: number
  failedCount: number
  slowCount: number
  abnormalCount: number
  slowThresholdMs: number
}

export async function fetchTraceList(params?: YcTraceQueryDTO, signal?: AbortSignal) {
  const value = await request.get<unknown>({
    url: '/api/engine/trace/list',
    params,
    signal
  })
  return parsePageResult(
    value,
    item => parseResponseRecord(item, 'trace list item') as YcExecLogVO
  )
}

export async function fetchTraceSummary(
  params?: YcTraceSummaryQueryDTO,
  signal?: AbortSignal
) {
  const value = await request.get<unknown>({
    url: '/api/engine/trace/summary',
    params,
    signal
  })
  return parseTraceSummary(value)
}

export async function fetchTraceDetail(
  traceId: string,
  signal?: AbortSignal,
  afterStepOrder?: number
) {
  const detail = await request.get<unknown>({
    url: `/api/engine/trace/${traceId}`,
    params: afterStepOrder == null ? undefined : { afterStepOrder },
    signal
  })
  return parseTraceDetail(detail)
}
