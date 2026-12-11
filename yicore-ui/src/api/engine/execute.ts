/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import request from '@/utils/http'
import axios from 'axios'
import { z } from 'zod'
import { ResponseProtocolError } from '@/types/common/response'
import { TRACE_STATUSES, traceEventSchema } from '@/utils/engine/trace-parser'
import type { YcExecStepVO, TraceStatus } from './trace'

export interface YcDebugRequest {
  chainName: string
  params?: Record<string, unknown>
  traceId?: string
}

export interface YcDebugResultVO {
  traceId?: string
  chainCode?: string
  chainVersion?: string
  compiledHash?: string
  traceStatus?: TraceStatus
  lastEventSequence?: number
  executionStatus?: string
  success?: boolean
  durationMs?: number
  message?: string
  data?: unknown
  steps?: YcExecStepVO[]
}

const optionalText = z.string().nullish().transform(value => value ?? undefined)
const optionalInteger = z.number().int().nonnegative().nullish().transform(value => value ?? undefined)
const debugResultSchema = z.object({
  traceId: z.string().min(1),
  chainCode: z.string().min(1),
  chainVersion: optionalText,
  compiledHash: optionalText,
  traceStatus: z.enum(TRACE_STATUSES).nullish().transform(value => value ?? undefined),
  lastEventSequence: optionalInteger,
  executionStatus: z.enum(['SUCCEEDED', 'FAILED', 'CANCELLED', 'TIMED_OUT', 'HALTED']),
  success: z.boolean(),
  durationMs: optionalInteger,
  message: optionalText,
  data: z.unknown().optional(),
  steps: z.array(traceEventSchema).nullish().transform(value => value ?? [])
})

export async function fetchDebugExecute(data: YcDebugRequest) {
  const value = await request.post<unknown>({
    // 覆盖合法的 600s 链预算，并为结果投影和轨迹收尾预留 30s。
    timeout: 630_000,
    url: '/api/engine/execute/debug',
    data
  })
  const parsed = debugResultSchema.safeParse(value)
  if (!parsed.success
      || (data.traceId != null && parsed.data.traceId !== data.traceId)
      || parsed.data.chainCode !== data.chainName.trim()
      || (parsed.data.executionStatus !== 'HALTED'
        && parsed.data.success !== (parsed.data.executionStatus === 'SUCCEEDED'))) {
    throw new ResponseProtocolError('Invalid debug execution result')
  }
  return parsed.data
}

/** 传输失败无法证明原执行已经停止；业务 envelope 失败仍由 ApiError 表达。 */
export function isDebugOutcomeUnknown(error: unknown): boolean {
  if (error instanceof ResponseProtocolError) return true
  if (!axios.isAxiosError(error)) return false
  const status = error.response?.status
  return status == null || status === 408 || status >= 500
}
