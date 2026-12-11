/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import type { ScriptPublishStatus } from '@/api/engine/script'

export type ScriptWorkflowStage = 'editing' | 'saved' | 'validated' | 'published'

export type ScriptStatusTagType = 'success' | 'primary' | 'danger' | 'warning' | 'info'

export interface ScriptPublishStatusMeta {
  label: string
  type: ScriptStatusTagType
}

export interface ScriptWorkflowInput {
  mode: 'add' | 'edit'
  dirty: boolean
  id?: string
  draftVersionNo?: number
  publishedVersionNo?: number
  sourceHash?: string
  publishStatus?: ScriptPublishStatus
}

export interface ScriptWorkflowState {
  stage: ScriptWorkflowStage
  validateBlockReason?: string
  publishBlockReason?: string
}

const publishStatusMeta: Record<ScriptPublishStatus, ScriptPublishStatusMeta> = {
  DRAFT_ONLY: { label: '草稿', type: 'info' },
  PUBLISHED: { label: '已发布', type: 'success' },
  DIRTY: { label: '有未发布变更', type: 'warning' },
  READY_TO_PUBLISH: { label: '待发布', type: 'primary' },
  VALIDATE_FAILED: { label: '校验失败', type: 'danger' }
}

export function getPublishStatusMeta(status: ScriptPublishStatus = 'DRAFT_ONLY') {
  return publishStatusMeta[status]
}

export function getScriptWorkflowState(input: ScriptWorkflowInput): ScriptWorkflowState {
  if (input.mode === 'add') {
    return {
      stage: 'editing',
      validateBlockReason: '请先创建脚本',
      publishBlockReason: '请先创建脚本'
    }
  }

  if (input.dirty) {
    return {
      stage: 'editing',
      validateBlockReason: '请先保存当前修改',
      publishBlockReason: '请先保存当前修改'
    }
  }

  const missingDraft = input.id == null || input.draftVersionNo == null || !input.sourceHash
  if (missingDraft) {
    return {
      stage: 'saved',
      validateBlockReason: '当前草稿缺少版本信息，请重新保存',
      publishBlockReason: '当前草稿缺少版本信息，请重新保存'
    }
  }

  if (input.publishStatus === 'READY_TO_PUBLISH') {
    return { stage: 'validated' }
  }

  if (
    input.publishStatus === 'PUBLISHED' &&
    input.publishedVersionNo != null &&
    input.publishedVersionNo === input.draftVersionNo
  ) {
    return {
      stage: 'published',
      publishBlockReason: '当前草稿已经发布'
    }
  }

  return {
    stage: 'saved',
    publishBlockReason: input.publishStatus === 'VALIDATE_FAILED'
      ? '请修复校验问题并重新校验'
      : '请先通过脚本校验'
  }
}
