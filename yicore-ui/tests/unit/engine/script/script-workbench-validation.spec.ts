/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { installTestSession } from '../../fixtures/session'
import { defineComponent } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { ElMessage } from 'element-plus'

import { fetchScriptById, fetchValidateScript, type YcScriptVO } from '@/api/engine/script'
import { useScriptWorkbench } from '@/views/engine/script/modules/use-script-workbench'

vi.mock('@/api/engine/script', () => ({
  fetchAddScript: vi.fn(), fetchUpdateScript: vi.fn(), fetchPublishScript: vi.fn(),
  fetchScriptById: vi.fn(), fetchValidateScript: vi.fn()
}))
vi.mock('element-plus', () => ({
  ElMessage: { success: vi.fn(), error: vi.fn() },
  ElMessageBox: { confirm: vi.fn() }
}))
vi.mock('vue-router', () => ({ onBeforeRouteLeave: vi.fn() }))

const script: YcScriptVO = {
  id: '7', permissions: ['script:read', 'script:edit'], scriptCode: 'orders', scriptName: '订单', language: 'groovy',
  scriptData: 'return 1', sourceHash: 'hash-7', draftVersionNo: 7,
  publishedVersionNo: 6, publishStatus: 'DIRTY', enable: 1, version: 3
}

beforeEach(() => {
  vi.clearAllMocks()
  vi.mocked(fetchScriptById).mockResolvedValue(script)
})

async function setup() {
  let workbench!: ReturnType<typeof useScriptWorkbench>
  const emit = vi.fn()
  const wrapper = mount(defineComponent({
    setup() {
      workbench = useScriptWorkbench({ mode: 'edit', scriptData: script }, emit)
      return () => null
    }
  }))
  await flushPromises()
  return { workbench, emit, wrapper }
}

describe('script workbench validation receipts', () => {
  it.each([
    ['SYNTAX_ERROR', 'unexpected token', '[SYNTAX_ERROR] unexpected token'],
    ['SYNTAX_ERROR', null, '[SYNTAX_ERROR] 脚本校验未通过'],
    [null, null, '脚本校验未通过']
  ])('reports a failed receipt with code=%s and message=%s', async (errorCode, message, expected) => {
    const { workbench, emit, wrapper } = await setup()
    vi.mocked(fetchValidateScript).mockResolvedValue({
      versionNo: 7, sourceHash: 'hash-7', success: false, errorCode, message,
      validatedAt: '2026-10-28T00:00:00Z'
    })
    vi.mocked(fetchScriptById).mockResolvedValue({ ...script, publishStatus: 'VALIDATE_FAILED' })

    await workbench.handleValidate()

    expect(fetchValidateScript).toHaveBeenCalledWith({ id: '7', versionNo: 7, sourceHash: 'hash-7' })
    expect(fetchScriptById).toHaveBeenCalledTimes(2)
    expect(ElMessage.error).toHaveBeenCalledWith(expected)
    expect(ElMessage.success).not.toHaveBeenCalled()
    expect(emit).not.toHaveBeenCalledWith('success')
    expect(workbench.workflow.value.publishBlockReason).toBeTruthy()
    expect(workbench.validating.value).toBe(false)
    wrapper.unmount()
  })

  it('announces success only for a successful receipt and refreshes the validated version', async () => {
    const { workbench, emit, wrapper } = await setup()
    vi.mocked(fetchValidateScript).mockResolvedValue({
      versionNo: 7, sourceHash: 'hash-7', success: true, errorCode: null, message: null,
      validatedAt: '2026-10-28T00:00:00Z'
    })
    vi.mocked(fetchScriptById).mockResolvedValue({ ...script, publishStatus: 'READY_TO_PUBLISH' })

    await workbench.handleValidate()

    expect(ElMessage.success).toHaveBeenCalledWith('脚本校验通过')
    expect(ElMessage.error).not.toHaveBeenCalled()
    expect(emit).toHaveBeenCalledWith('success')
    expect(workbench.workflow.value.publishBlockReason).toBeUndefined()
    expect(workbench.validating.value).toBe(false)
    wrapper.unmount()
  })
})

beforeEach(() => { installTestSession(['script:read', 'script:edit']) })
