/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { describe, expect, it } from 'vitest'
import {
  getPublishStatusMeta,
  getScriptWorkflowState
} from '@/views/engine/script/modules/script-status'

describe('script workflow state', () => {
  it('blocks validation and publishing until a new script is created', () => {
    const state = getScriptWorkflowState({ mode: 'add', dirty: true })

    expect(state.validateBlockReason).toBe('请先创建脚本')
    expect(state.publishBlockReason).toBe('请先创建脚本')
    expect(state.stage).toBe('editing')
  })

  it('blocks validation and publishing while an edit has unsaved changes', () => {
    const state = getScriptWorkflowState({
      mode: 'edit',
      dirty: true,
      id: '7',
      draftVersionNo: 4,
      sourceHash: 'hash-4',
      publishStatus: 'DIRTY'
    })

    expect(state.validateBlockReason).toBe('请先保存当前修改')
    expect(state.publishBlockReason).toBe('请先保存当前修改')
    expect(state.stage).toBe('editing')
  })

  it('allows validation after the exact draft identity is available', () => {
    const state = getScriptWorkflowState({
      mode: 'edit',
      dirty: false,
      id: '7',
      draftVersionNo: 4,
      sourceHash: 'hash-4',
      publishStatus: 'DIRTY'
    })

    expect(state.validateBlockReason).toBeUndefined()
    expect(state.publishBlockReason).toBe('请先通过脚本校验')
    expect(state.stage).toBe('saved')
  })

  it('explains when a saved script has no exact draft identity', () => {
    const state = getScriptWorkflowState({
      mode: 'edit',
      dirty: false,
      id: '7',
      publishStatus: 'DRAFT_ONLY'
    })

    expect(state.validateBlockReason).toBe('当前草稿缺少版本信息，请重新保存')
    expect(state.publishBlockReason).toBe('当前草稿缺少版本信息，请重新保存')
    expect(state.stage).toBe('saved')
  })

  it('unlocks publishing for an exact validated draft', () => {
    const state = getScriptWorkflowState({
      mode: 'edit',
      dirty: false,
      id: '7',
      draftVersionNo: 4,
      sourceHash: 'hash-4',
      publishStatus: 'READY_TO_PUBLISH'
    })

    expect(state.validateBlockReason).toBeUndefined()
    expect(state.publishBlockReason).toBeUndefined()
    expect(state.stage).toBe('validated')
  })

  it('marks a synchronized published version as published', () => {
    const state = getScriptWorkflowState({
      mode: 'edit',
      dirty: false,
      id: '7',
      draftVersionNo: 4,
      publishedVersionNo: 4,
      sourceHash: 'hash-4',
      publishStatus: 'PUBLISHED'
    })

    expect(state.stage).toBe('published')
    expect(state.publishBlockReason).toBe('当前草稿已经发布')
  })
})

describe('script publish status metadata', () => {
  it.each([
    ['PUBLISHED', '已发布', 'success'],
    ['READY_TO_PUBLISH', '待发布', 'primary'],
    ['VALIDATE_FAILED', '校验失败', 'danger'],
    ['DIRTY', '有未发布变更', 'warning'],
    ['DRAFT_ONLY', '草稿', 'info']
  ] as const)('maps %s to a stable label and semantic type', (status, label, type) => {
    expect(getPublishStatusMeta(status)).toMatchObject({ label, type })
  })
})
