/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import request from '@/utils/http'

export interface YcMetricsQueryDTO {
  startTime: string
  endTime: string
  chainName?: string
  executeMode?: string
  environmentCode?: 'development' | 'test' | 'production'
  topN?: number
  bucket?: 'hour' | 'day'
  orderBy?: 'fail' | 'avgDuration'
}

export interface YcMetricsOverviewVO {
  totalCount: number
  successCount: number
  failCount: number
  runningCount: number
  successRate: number | null
  avgDurationMs: number | null
  p50DurationMs: number | null
  p95DurationMs: number | null
  p99DurationMs: number | null
  sampleSize: number
  percentileApproximate?: boolean
}

export interface YcMetricsTrendPointVO {
  bucketStart: string
  totalCount: number
  successCount: number
  failCount: number
  successRate: number | null
  avgDurationMs: number | null
}

export interface YcMetricsChainTopVO {
  chainName: string
  totalCount: number
  successCount: number
  failCount: number
  successRate: number | null
  avgDurationMs: number | null
  p95DurationMs: number | null
  percentileApproximate: boolean
}

export interface YcMetricsNodeTopVO {
  chainCode: string
  nodeId: string
  nodeName: string
  nodeType: string
  failCount: number
  totalCount: number
  failRate: number | null
  avgDurationMs: number | null
  p95DurationMs: number | null
  percentileApproximate: boolean
}

export interface YcDecisionRuleMetricVO {
  chainCode: string
  chainVersion: string
  nodeId: string
  nodeName: string
  ruleId: string
  resultCode: string
  hitPolicy: string
  matchedCount: number
  selectedCount: number
  evaluationCount: number
  hitRate: number | null
}

export function fetchMetricsOverview(params: YcMetricsQueryDTO, signal?: AbortSignal) {
  return request.get<YcMetricsOverviewVO>({ url: '/api/engine/metrics/overview', params, signal })
}

export function fetchMetricsTrend(params: YcMetricsQueryDTO, signal?: AbortSignal) {
  return request.get<YcMetricsTrendPointVO[]>({ url: '/api/engine/metrics/trend', params, signal })
}

export function fetchMetricsChainTop(params: YcMetricsQueryDTO, signal?: AbortSignal) {
  return request.get<YcMetricsChainTopVO[]>({ url: '/api/engine/metrics/chain-top', params, signal })
}

export function fetchMetricsNodeTop(params: YcMetricsQueryDTO, signal?: AbortSignal) {
  return request.get<YcMetricsNodeTopVO[]>({ url: '/api/engine/metrics/node-top', params, signal })
}

export function fetchMetricsDecisionRules(params: YcMetricsQueryDTO, signal?: AbortSignal) {
  return request.get<YcDecisionRuleMetricVO[]>({ url: '/api/engine/metrics/decision-rules', params, signal })
}
