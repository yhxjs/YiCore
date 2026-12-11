/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import request from '@/utils/http'
import { parsePageResult, parseResponseRecord } from '@/types/common/response'

export type ScriptPublishStatus =
  | 'DRAFT_ONLY'
  | 'PUBLISHED'
  | 'DIRTY'
  | 'READY_TO_PUBLISH'
  | 'VALIDATE_FAILED'

export interface YcScriptVO {
  permissions?: string[]
  id?: string
  scriptCode?: string
  scriptName?: string
  language?: string
  scriptData?: string
  sourceHash?: string
  draftVersionNo?: number
  publishedVersionNo?: number
  publishStatus?: ScriptPublishStatus
  registryRevision?: number
  /** 1启用 0停用 */
  enable?: number
  version?: number
  createBy?: string
  createTime?: string
  updateBy?: string
  updateTime?: string
}

export interface YcScriptQueryDTO {
  current?: number
  size?: number
  scriptCode?: string
  scriptName?: string
  language?: string
  enable?: number
}

const isExternalId = (value: unknown): value is string =>
  typeof value === 'string' && value.length > 0

// 列表项可选字段：null 视为缺省丢弃，保证输出始终符合 VO 的可选语义
const isOptionalString = (value: unknown): value is string | null | undefined =>
  value === undefined || value === null || typeof value === 'string'

const isOptionalFiniteNumber = (value: unknown): value is number | null | undefined =>
  value === undefined || value === null
    || (typeof value === 'number' && Number.isFinite(value))

const isEnableFlag = (value: unknown): value is 0 | 1 | null | undefined =>
  value === undefined || value === null || value === 0 || value === 1

const isScriptPublishStatus = (value: unknown): value is ScriptPublishStatus =>
  value === 'DRAFT_ONLY'
  || value === 'PUBLISHED'
  || value === 'DIRTY'
  || value === 'READY_TO_PUBLISH'
  || value === 'VALIDATE_FAILED'

function parseScriptListItem(value: unknown): YcScriptVO {
  const record = parseResponseRecord(value, 'script list item')
  if (!isExternalId(record.id)
      || !isOptionalString(record.scriptCode)
      || !isOptionalString(record.scriptName)
      || !isOptionalString(record.language)
      || !isOptionalString(record.scriptData)
      || !isOptionalString(record.sourceHash)
      || !isOptionalFiniteNumber(record.draftVersionNo)
      || !isOptionalFiniteNumber(record.publishedVersionNo)
      || !isScriptPublishStatus(record.publishStatus)
      || !isOptionalFiniteNumber(record.registryRevision)
      || !isEnableFlag(record.enable)
      || !isOptionalFiniteNumber(record.version)
      || !isOptionalString(record.createBy)
      || !isOptionalString(record.createTime)
      || !isOptionalString(record.updateBy)
      || !isOptionalString(record.updateTime)) {
    throw new TypeError('Invalid script list item')
  }

  return {
    id: record.id,
    ...(record.scriptCode == null ? {} : { scriptCode: record.scriptCode }),
    ...(record.scriptName == null ? {} : { scriptName: record.scriptName }),
    ...(record.language == null ? {} : { language: record.language }),
    ...(record.scriptData == null ? {} : { scriptData: record.scriptData }),
    ...(record.sourceHash == null ? {} : { sourceHash: record.sourceHash }),
    ...(record.draftVersionNo == null ? {} : { draftVersionNo: record.draftVersionNo }),
    ...(record.publishedVersionNo == null ? {} : { publishedVersionNo: record.publishedVersionNo }),
    publishStatus: record.publishStatus,
    ...(record.registryRevision == null ? {} : { registryRevision: record.registryRevision }),
    ...(record.enable == null ? {} : { enable: record.enable }),
    ...(record.version == null ? {} : { version: record.version }),
    ...(record.createBy == null ? {} : { createBy: record.createBy }),
    ...(record.createTime == null ? {} : { createTime: record.createTime }),
    ...(record.updateBy == null ? {} : { updateBy: record.updateBy }),
    ...(record.updateTime == null ? {} : { updateTime: record.updateTime })
  }
}

export interface YcScriptDTO {
  id?: string
  scriptCode: string
  scriptName?: string
  language: string
  scriptData: string
  enable?: number
  version?: number
}

export interface YcScriptValidateDTO {
  id: string
  versionNo: number
  sourceHash: string
}

export interface ScriptValidationReceipt {
  versionNo: number
  sourceHash: string
  success: boolean
  errorCode: string | null
  message: string | null
  validatedAt: string
}

export async function fetchScriptList(params?: YcScriptQueryDTO, signal?: AbortSignal) {
  const value = await request.get<unknown>({
    url: '/api/engine/script/list',
    params,
    signal
  })
  return parsePageResult(value, parseScriptListItem)
}

export function fetchScriptById(id: string) {
  return request.get<YcScriptVO>({
    url: `/api/engine/script/${id}`
  })
}

export function fetchAddScript(data: YcScriptDTO) {
  return request.post<YcScriptVO>({
    url: '/api/engine/script/authoring',
    data
  })
}

export function fetchUpdateScript(data: YcScriptDTO) {
  return request.put<YcScriptVO>({
    url: `/api/engine/script/authoring/${data.id}`,
    params: { optimisticVersion: data.version },
    data
  })
}

export function fetchEnableScript(id: string, enable: number) {
  return request.put<void>({
    url: `/api/engine/script/enable/${id}`,
    params: { enable }
  })
}

export function fetchDeleteScript(id: string) {
  return request.del<void>({
    url: `/api/engine/script/${id}`
  })
}

export function fetchValidateScript(data: YcScriptValidateDTO) {
  return request.post<ScriptValidationReceipt>({
    // 脚本校验经 worker 编译，可能超过全局 30s，单独放宽
    timeout: 120_000,
    url: `/api/engine/script/${data.id}/validate`,
    data
  })
}

export function fetchPublishScript(data: YcScriptValidateDTO) {
  return request.post<YcScriptVO>({
    url: `/api/engine/script/${data.id}/publish`,
    data
  })
}
