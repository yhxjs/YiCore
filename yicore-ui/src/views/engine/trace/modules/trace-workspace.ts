/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import type {
  TraceAttentionType,
  YcExecLogVO,
  YcExecStepVO
} from '@/api/engine/trace'

export type TraceSegment = 'attention' | 'all' | 'failed' | 'slow' | 'abnormal'
export type TraceTimePreset = 'lastHour' | 'today' | 'custom'
export type TraceStatusTone = 'primary' | 'success' | 'warning' | 'danger' | 'info'

export interface TraceTimeRange {
  startTimeFrom: string
  startTimeTo: string
}

export interface TraceStatusMeta {
  label: string
  tone: TraceStatusTone
}

const pad = (value: number) => String(value).padStart(2, '0')

const formatLocalDateTime = (value: Date) => [
  value.getFullYear(),
  '-',
  pad(value.getMonth() + 1),
  '-',
  pad(value.getDate()),
  ' ',
  pad(value.getHours()),
  ':',
  pad(value.getMinutes()),
  ':',
  pad(value.getSeconds())
].join('')

export function recentHourRange(now = new Date()): TraceTimeRange {
  return {
    startTimeFrom: formatLocalDateTime(new Date(now.getTime() - 60 * 60 * 1000)),
    startTimeTo: formatLocalDateTime(now)
  }
}

export function todayRange(now = new Date()): TraceTimeRange {
  const start = new Date(now)
  start.setHours(0, 0, 0, 0)
  return {
    startTimeFrom: formatLocalDateTime(start),
    startTimeTo: formatLocalDateTime(now)
  }
}

export function toAbsoluteTraceTime(value?: string): string | undefined {
  return value ? new Date(value.replace(' ', 'T')).toISOString() : undefined
}

export function absoluteTracePresetRange(
  preset: Exclude<TraceTimePreset, 'custom'>,
  now = new Date()
): TraceTimeRange {
  const start = preset === 'lastHour'
    ? new Date(now.getTime() - 60 * 60 * 1000)
    : new Date(now.getFullYear(), now.getMonth(), now.getDate())
  return {
    startTimeFrom: start.toISOString(),
    startTimeTo: now.toISOString()
  }
}

export function attentionTypeForSegment(
  segment: TraceSegment
): TraceAttentionType | undefined {
  if (segment === 'attention') return 'ATTENTION'
  if (segment === 'failed') return 'FAILED'
  if (segment === 'slow') return 'SLOW'
  if (segment === 'abnormal') return 'TRACE_ABNORMAL'
  return undefined
}

export function formatTraceStatus(trace: YcExecLogVO): TraceStatusMeta {
  if (trace.traceStatus === 'INCOMPLETE') {
    return { label: '轨迹不完整', tone: 'warning' }
  }
  if (trace.traceStatus === 'UNKNOWN') {
    return { label: '状态未知', tone: 'info' }
  }
  if (trace.traceStatus === 'RUNNING') {
    return { label: '执行中', tone: 'primary' }
  }
  if (trace.success === 0) {
    return { label: '执行失败', tone: 'danger' }
  }
  if (trace.success === 1) {
    return { label: '执行成功', tone: 'success' }
  }
  return { label: '结果未确定', tone: 'info' }
}

export function summarizeTraceEvents(events: readonly YcExecStepVO[]): YcExecStepVO[] {
  return [...events]
    .filter(event =>
      event.eventType === 'CHAIN_STARTED'
      || event.eventType === 'CHAIN_FINISHED'
      || event.eventType === 'NODE_FAILED'
      || event.success === 0
      || Boolean(event.errorMsg?.trim())
    )
    .sort((left, right) => left.stepOrder - right.stepOrder)
}
