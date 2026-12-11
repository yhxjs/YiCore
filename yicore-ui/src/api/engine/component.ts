/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import request from '@/utils/http'

export interface YcComponentVO {
  nodeId?: string
  nodeName?: string
  source?: string
  type?: string
  /** 1启用 0停用 */
  enable?: number
  configSchema?: Record<string, unknown>
  authoring?: boolean
}

export function fetchComponentList() {
  return request.get<YcComponentVO[]>({
    url: '/api/engine/component/list'
  })
}

export interface YcComponentTryRunRequest {
  componentId: string
  cmpData?: Record<string, unknown>
  mockContext?: Record<string, unknown>
}

export interface YcComponentTryRunResultVO {
  success?: boolean
  durationMs?: number
  message?: string
  errorMsg?: string
  contextBefore?: Record<string, unknown>
  contextAfter?: Record<string, unknown>
}

/** 单组件试跑（不落轨迹） */
export function fetchComponentTryRun(data: YcComponentTryRunRequest) {
  return request.post<YcComponentTryRunResultVO>({
    // 单组件试跑按组件 resilience 预算运行，可能超过全局 30s，单独放宽
    timeout: 120_000,
    url: '/api/engine/component/try-run',
    data
  })
}
