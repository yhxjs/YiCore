/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus, { ElMessage, ElMessageBox, type MessageBoxData } from 'element-plus'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const flowApi = vi.hoisted(() => ({
  fetchFlows: vi.fn(),
  fetchPublishedFlowContract: vi.fn()
}))

vi.mock('@/api/engine/business-flow', () => flowApi)

const executeApi = vi.hoisted(() => ({ fetchDebugExecute: vi.fn() }))
vi.mock('@/api/engine/execute', async importOriginal => ({
  ...await importOriginal<typeof import('@/api/engine/execute')>(),
  fetchDebugExecute: executeApi.fetchDebugExecute
}))

const http = vi.hoisted(() => ({ post: vi.fn() }))
vi.mock('@/utils/http', () => ({ default: http }))

const navigate = vi.hoisted(() => ({ push: vi.fn() }))
vi.mock('vue-router', () => ({
  useRoute: () => ({ query: {} }),
  useRouter: () => navigate
}))

const clipboard = vi.hoisted(() => ({ copy: vi.fn() }))
vi.mock('@vueuse/core', async () => {
  const vue = await vi.importActual<typeof import('vue')>('vue')
  return {
    useClipboard: () => ({ copy: clipboard.copy, isSupported: vue.ref(true) }),
    useMediaQuery: () => vue.computed(() => false)
  }
})

import DebugPage from '@/views/engine/debug/index.vue'
import type { FieldSchema } from '@/types/engine/field-schema'

function contract(inputSchema: FieldSchema = { type: 'object' }) {
  return { version: 1, inputSchema, outputSchema: { type: 'object' } as FieldSchema }
}
function contractWithInput(name: string) {
  return contract({ type: 'object', properties: { [name]: { type: 'string' } }, required: [name] })
}
function deferredVersion() {
  let resolve!: (value: ReturnType<typeof contract>) => void
  const promise = new Promise<ReturnType<typeof contract>>(done => { resolve = done })
  return { promise, resolve }
}

async function selectChain(wrapper: Awaited<ReturnType<typeof mount>>, chainName: string) {
  wrapper.findComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', chainName)
  await flushPromises()
}

describe('engine debug page', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    flowApi.fetchFlows.mockResolvedValue({ list: ['slow-chain', 'failed-chain', 'chain-a', 'chain-b']
      .map(code => ({ id: code, code, name: code, publishedVersion: 1 })), total: 4 })
    flowApi.fetchPublishedFlowContract.mockResolvedValue(contract())
  })

  const row: FieldSchema = { type: 'object', properties: { id: { type: 'string' } }, required: ['id'] }
  const list: FieldSchema = { type: 'array', items: row, minItems: 1 }
  it.each([
    { name: 'accepts object rows', field: list, params: { items: [{ id: 'A' }, { id: 'B' }] }, allowed: true },
    { name: 'accepts nested lists', field: { type: 'array', items: list }, params: { items: [[{ id: 'A' }]] }, allowed: true },
    { name: 'rejects an empty list', field: list, params: { items: [] }, allowed: false },
    { name: 'rejects a missing row field', field: list, params: { items: [{ id: 'A' }, {}] }, allowed: false },
    { name: 'rejects a null row', field: list, params: { items: [null] }, allowed: false },
    { name: 'rejects a null field', field: list, params: { items: [{ id: null }] }, allowed: false },
    { name: 'rejects a wrong field type', field: list, params: { items: [{ id: 3 }] }, allowed: false },
    { name: 'rejects a missing list', field: list, params: {}, allowed: false },
    { name: 'rejects unknown fields', field: list, params: { items: [{ id: 'A', private: true }] }, allowed: false },
    { name: 'accepts numeric object keys', field: { type: 'object', properties: { '00': row }, required: ['00'] }, params: { items: { '00': { id: 'A' } } }, allowed: true }
  ])('$name when checking published fields', async ({ field, params, allowed }) => {
    flowApi.fetchPublishedFlowContract.mockResolvedValue(contract({ type: 'object', properties: { items: field as FieldSchema }, required: ['items'] }))
    executeApi.fetchDebugExecute.mockResolvedValue({ success: true, steps: [] })
    const warning = vi.spyOn(ElMessage, 'warning')
    const wrapper = mount(DebugPage, { global: { plugins: [ElementPlus] } })
    try {
      await flushPromises()
      await selectChain(wrapper, 'chain-a')
      expect(wrapper.text()).toContain('items')
      await wrapper.get('textarea').setValue(JSON.stringify(params))
      await wrapper.findAll('button').find(button => button.text().includes('执行试跑'))!.trigger('click')
      await flushPromises()
      expect(executeApi.fetchDebugExecute).toHaveBeenCalledTimes(allowed ? 1 : 0)
      if (allowed) expect(executeApi.fetchDebugExecute).toHaveBeenCalledWith(expect.objectContaining({ chainName: 'chain-a', params }))
      else expect(warning).toHaveBeenCalledWith(expect.stringContaining('输入字段校验失败'))
    } finally { wrapper.unmount(); warning.mockRestore() }
  })

  it('applies declared defaults before sending the request', async () => {
    flowApi.fetchPublishedFlowContract.mockResolvedValue(contract({ type: 'object', properties: { name: { type: 'string', default: '访客' } }, required: ['name'] }))
    executeApi.fetchDebugExecute.mockResolvedValue({ success: true, steps: [] })
    const wrapper = mount(DebugPage, { global: { plugins: [ElementPlus] } })
    try {
      await flushPromises(); await selectChain(wrapper, 'chain-a')
      expect(wrapper.get<HTMLInputElement>('input[aria-label="name"]').element.value).toBe('访客')
      expect(JSON.parse(wrapper.get<HTMLTextAreaElement>('textarea').element.value)).toEqual({ name: '访客' })
      await wrapper.findAll('button').find(button => button.text().includes('执行试跑'))!.trigger('click')
      await flushPromises()
      expect(executeApi.fetchDebugExecute).toHaveBeenCalledWith(expect.objectContaining({ params: { name: '访客' } }))
    } finally { wrapper.unmount() }
  })

  it('synchronizes editable fields with pasted JSON and copies the formatted request without changing supplied values', async () => {
    flowApi.fetchPublishedFlowContract.mockResolvedValue(contract({ type: 'object', properties: {
      name: { type: 'string', default: '访客' }, count: { type: 'integer', default: 3 },
      enabled: { type: 'boolean', default: true }, note: { type: ['string', 'null'], default: '备注' },
      customer: { type: 'object', default: {}, properties: { phone: { type: 'string', default: '' } } }
    }, required: ['name', 'count', 'enabled'] }))
    executeApi.fetchDebugExecute.mockResolvedValue({ success: true, steps: [] })
    const wrapper = mount(DebugPage, { global: { plugins: [ElementPlus] } })
    try {
      await flushPromises(); await selectChain(wrapper, 'chain-a')
      const json = wrapper.get<HTMLTextAreaElement>('textarea')
      expect(JSON.parse(json.element.value).customer).toEqual({ phone: '' })
      await wrapper.get('input[aria-label="name"]').setValue('Emily')
      expect(JSON.parse(json.element.value).name).toBe('Emily')
      const pasted = { name: '', count: 0, enabled: false, note: null, customer: { phone: '123' } }
      await json.setValue(JSON.stringify(pasted))
      expect(wrapper.get<HTMLInputElement>('input[aria-label="name"]').element.value).toBe('')
      expect(wrapper.get<HTMLInputElement>('input[aria-label="count"]').element.value).toBe('0')
      expect(wrapper.text()).toContain('否（false）')
      expect(wrapper.get<HTMLInputElement>('input[aria-label="phone"]').element.value).toBe('123')
      await wrapper.findAll('button').find(button => button.text() === '格式化')!.trigger('click')
      expect(json.element.value).toBe(JSON.stringify(pasted, null, 2))
      await wrapper.findAll('button').find(button => button.text() === '复制 JSON')!.trigger('click')
      await flushPromises()
      expect(clipboard.copy).toHaveBeenCalledWith(json.element.value)
      expect(executeApi.fetchDebugExecute).not.toHaveBeenCalled()
      await wrapper.findAll('button').find(button => button.text().includes('执行试跑'))!.trigger('click')
      await flushPromises()
      expect(executeApi.fetchDebugExecute).toHaveBeenCalledWith(expect.objectContaining({ params: pasted }))
      expect(JSON.parse(json.element.value)).toEqual(pasted)
    } finally { wrapper.unmount() }
  })

  it('keeps malformed JSON for correction, blocks submission and preserves unknown fields for validation', async () => {
    flowApi.fetchPublishedFlowContract.mockResolvedValue(contractWithInput('name'))
    const wrapper = mount(DebugPage, { global: { plugins: [ElementPlus] } })
    const warning = vi.spyOn(ElMessage, 'warning')
    try {
      await flushPromises(); await selectChain(wrapper, 'chain-a')
      await wrapper.get('input[aria-label="name"]').setValue('Emily')
      const json = wrapper.get<HTMLTextAreaElement>('textarea')
      await json.setValue('{"name":')
      expect(json.element.value).toBe('{"name":')
      expect(wrapper.text()).toContain('请求参数不是合法 JSON')
      expect(wrapper.get('.params-paused').attributes('inert')).toBeDefined()
      expect(wrapper.get<HTMLInputElement>('input[aria-label="name"]').element.value).toBe('Emily')
      await wrapper.findAll('button').find(button => button.text().includes('执行试跑'))!.trigger('click')
      expect(executeApi.fetchDebugExecute).not.toHaveBeenCalled()
      await json.setValue('{"name":"Ada","extra":1}')
      expect(wrapper.find('.params-paused').exists()).toBe(false)
      expect(wrapper.get<HTMLInputElement>('input[aria-label="name"]').element.value).toBe('Ada')
      await wrapper.findAll('button').find(button => button.text() === '格式化')!.trigger('click')
      expect(JSON.parse(json.element.value)).toEqual({ name: 'Ada', extra: 1 })
      await wrapper.findAll('button').find(button => button.text().includes('执行试跑'))!.trigger('click')
      expect(executeApi.fetchDebugExecute).not.toHaveBeenCalled()
      expect(warning).toHaveBeenLastCalledWith(expect.stringContaining('UNKNOWN_FIELD'))
    } finally { wrapper.unmount(); warning.mockRestore() }
  })

  it('restores visible defaults on reset and replaces parameters when switching flows', async () => {
    flowApi.fetchPublishedFlowContract.mockImplementation((id: string) => Promise.resolve(contract({ type: 'object', properties:
      id === 'chain-a' ? { name: { type: 'string', default: '访客' } } : { enabled: { type: 'boolean', default: false } }
    })))
    const wrapper = mount(DebugPage, { global: { plugins: [ElementPlus] } })
    try {
      await flushPromises(); await selectChain(wrapper, 'chain-a')
      await wrapper.get('input[aria-label="name"]').setValue('Emily')
      await wrapper.findAll('button').find(button => button.text() === '重置参数')!.trigger('click')
      expect(wrapper.get<HTMLInputElement>('input[aria-label="name"]').element.value).toBe('访客')
      expect(JSON.parse(wrapper.get<HTMLTextAreaElement>('textarea').element.value)).toEqual({ name: '访客' })
      await selectChain(wrapper, 'chain-b')
      expect(JSON.parse(wrapper.get<HTMLTextAreaElement>('textarea').element.value)).toEqual({ enabled: false })
      expect(wrapper.find('input[aria-label="name"]').exists()).toBe(false)
    } finally { wrapper.unmount() }
  })

  it('keeps an unknown outcome and trace lookup after a network timeout', async () => {
    executeApi.fetchDebugExecute.mockRejectedValue(Object.assign(new Error('timeout'), {
      isAxiosError: true, code: 'ECONNABORTED'
    }))
    const wrapper = mount(DebugPage, { global: { plugins: [ElementPlus] } })
    await flushPromises()
    await selectChain(wrapper, 'slow-chain')
    await wrapper.findAll('button').find(button => button.text().includes('执行试跑'))!.trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="debug-result-panel"]').text()).toContain('结果未知')
    const call = executeApi.fetchDebugExecute.mock.calls[0]
    if (!call) throw new Error('debug request was not sent')
    const sent = call[0]
    expect(sent.traceId).toMatch(/^[0-9a-f]{32}$/)
    expect(wrapper.text()).toContain(sent.traceId)
    const confirm = vi.spyOn(ElMessageBox, 'confirm').mockRejectedValue('cancel')
    await wrapper.findAll('button').find(button => button.text().includes('执行试跑'))!.trigger('click')
    await flushPromises()
    expect(confirm).toHaveBeenCalled()
    expect(executeApi.fetchDebugExecute).toHaveBeenCalledTimes(1)
    expect(wrapper.text()).toContain(sent.traceId)
    confirm.mockRestore()
    await wrapper.findAll('button').find(button => button.text().includes('查看轨迹'))!.trigger('click')
    expect(navigate.push).toHaveBeenCalledWith({ path: '/engine/trace', query: { traceId: sent.traceId } })
    wrapper.unmount()
  })

  it('keeps an explicit business failure distinct from an unknown network outcome', async () => {
    executeApi.fetchDebugExecute.mockResolvedValue({ success: false, message: 'business rejected' })
    const wrapper = mount(DebugPage, { global: { plugins: [ElementPlus] } })
    await flushPromises()
    await selectChain(wrapper, 'failed-chain')
    await wrapper.findAll('button').find(button => button.text().includes('执行试跑'))!.trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="debug-result-panel"]').text()).toContain('失败')
    expect(wrapper.get('[data-testid="debug-result-panel"]').text()).not.toContain('结果未知')
    wrapper.unmount()
  })

  it.each(['null', 'empty', 'invalid success', 'missing trace', 'wrong trace', 'missing status'])(
    'preserves trace lookup and confirms retries when the API data is %s', async invalid => {
        const actual = await vi.importActual<typeof import('@/api/engine/execute')>('@/api/engine/execute')
      executeApi.fetchDebugExecute.mockImplementation(actual.fetchDebugExecute)
      http.post.mockImplementation(({ data }: { data: { traceId: string } }) => {
        const valid = { traceId: data.traceId, chainCode: 'slow-chain', success: true,
          executionStatus: 'SUCCEEDED', traceStatus: 'COMPLETE', steps: [] }
        const result = invalid === 'null' ? null : invalid === 'empty' ? {}
          : invalid === 'invalid success' ? { ...valid, success: 'false' }
            : invalid === 'missing trace' ? { ...valid, traceId: undefined }
              : invalid === 'wrong trace' ? { ...valid, traceId: 'other-execution' }
                : { ...valid, executionStatus: undefined }
        return Promise.resolve(result)
      })
      const confirm = vi.spyOn(ElMessageBox, 'confirm').mockRejectedValue('cancel')
      const wrapper = mount(DebugPage, { global: { plugins: [ElementPlus] } })
      try {
        await flushPromises()
        await selectChain(wrapper, 'slow-chain')
        const execute = wrapper.findAll('button').find(button => button.text().includes('执行试跑'))!
        await execute.trigger('click')
        await flushPromises()
        const sent = executeApi.fetchDebugExecute.mock.calls[0]?.[0]
        expect(wrapper.get('[data-testid="debug-result-panel"]').text()).toContain('结果未知')
        expect(wrapper.text()).toContain(sent.traceId)
        await execute.trigger('click')
        await flushPromises()
        expect(confirm).toHaveBeenCalledOnce()
        expect(executeApi.fetchDebugExecute).toHaveBeenCalledTimes(1)
        await wrapper.findAll('button').find(button => button.text().includes('查看轨迹'))!.trigger('click')
        expect(navigate.push).toHaveBeenCalledWith({ path: '/engine/trace', query: { traceId: sent.traceId } })
      } finally {
        wrapper.unmount()
        confirm.mockRestore()
      }
    }
  )

  it('keeps the latest chain contract when version details arrive out of order', async () => {
    const slow = deferredVersion()
    const fast = deferredVersion()
    flowApi.fetchFlows.mockResolvedValue({
      list: [
        { id: 'a-1', code: 'chain-a', enable: 1, publishedVersion: 2 },
        { id: 'b-1', code: 'chain-b', enable: 1, publishedVersion: 5 }
      ],
      total: 2
    })
    flowApi.fetchPublishedFlowContract.mockImplementation((id: string) =>
      id === 'a-1' ? slow.promise : fast.promise
    )
    const wrapper = mount(DebugPage, { global: { plugins: [ElementPlus] } })
    await flushPromises()

    await selectChain(wrapper, 'chain-a')
    await selectChain(wrapper, 'chain-b')
    fast.resolve(contractWithInput('fastInput'))
    await flushPromises()

    expect(wrapper.text()).toContain('fastInput')

    slow.resolve(contractWithInput('slowInput'))
    await flushPromises()

    expect(wrapper.text()).toContain('fastInput')
    expect(wrapper.text()).not.toContain('slowInput')

    wrapper.unmount()
  })

  it('clears the previous contract and blocks execution while the selected chain contract is loading', async () => {
    const pending = deferredVersion()
    flowApi.fetchFlows.mockResolvedValue({
      list: [
        { id: 'a-1', code: 'chain-a', publishedVersion: 2 },
        { id: 'b-1', code: 'chain-b', publishedVersion: 5 }
      ],
      total: 2
    })
    flowApi.fetchPublishedFlowContract.mockImplementation((id: string) => id === 'a-1'
      ? Promise.resolve(contractWithInput('requiredOnlyByA'))
      : pending.promise)
    executeApi.fetchDebugExecute.mockResolvedValue({ success: true, steps: [] })
    const warning = vi.spyOn(ElMessage, 'warning')
    const wrapper = mount(DebugPage, { global: { plugins: [ElementPlus] } })
    try {
      await flushPromises()
      await selectChain(wrapper, 'chain-a')
      expect(wrapper.text()).toContain('requiredOnlyByA')
      await selectChain(wrapper, 'chain-b')
      const execute = wrapper.findAll('button').find(button => button.text().includes('执行试跑'))!

      expect(wrapper.text()).not.toContain('requiredOnlyByA')
      expect(wrapper.text()).toContain('正在加载输入字段')
      expect(execute.attributes('disabled')).toBeDefined()
      await execute.trigger('click')
      expect(executeApi.fetchDebugExecute).not.toHaveBeenCalled()
      expect(warning).not.toHaveBeenCalledWith('缺少必填入参：requiredOnlyByA')

      pending.resolve(contractWithInput('requiredOnlyByB'))
      await flushPromises()
      await wrapper.get('textarea').setValue('{"requiredOnlyByB":"B"}')
      expect(execute.attributes('disabled')).toBeUndefined()
      await execute.trigger('click')
      await flushPromises()
      expect(executeApi.fetchDebugExecute).toHaveBeenCalledWith(expect.objectContaining({
        chainName: 'chain-b', params: { requiredOnlyByB: 'B' }
      }))
    } finally {
      wrapper.unmount()
      warning.mockRestore()
    }
  })

  it.each(['network failure', 'invalid schema'])('keeps a failed contract unavailable until an explicit retry succeeds: %s', async failure => {
    flowApi.fetchFlows.mockResolvedValue({
      list: [{ id: 'a-1', code: 'chain-a', publishedVersion: 2 }], total: 1
    })
    if (failure === 'network failure') {
      flowApi.fetchPublishedFlowContract.mockRejectedValueOnce(new Error('unavailable'))
    } else {
      flowApi.fetchPublishedFlowContract.mockResolvedValueOnce({ version: 1, inputSchema: {} })
    }
    flowApi.fetchPublishedFlowContract.mockResolvedValue(contractWithInput('required'))
    executeApi.fetchDebugExecute.mockResolvedValue({ success: true, steps: [] })
    const wrapper = mount(DebugPage, { global: { plugins: [ElementPlus] } })
    try {
      await flushPromises()
      await selectChain(wrapper, 'chain-a')
      const execute = wrapper.findAll('button').find(button => button.text().includes('执行试跑'))!
      expect(wrapper.text()).toContain('输入字段加载失败')
      expect(execute.attributes('disabled')).toBeDefined()
      await execute.trigger('click')
      expect(executeApi.fetchDebugExecute).not.toHaveBeenCalled()

      await wrapper.findAll('button').find(button => button.text() === '重试')!.trigger('click')
      await flushPromises()
      expect(flowApi.fetchPublishedFlowContract).toHaveBeenCalledTimes(2)
      expect(wrapper.text()).not.toContain('输入字段加载失败')
      expect(wrapper.text()).toContain('required')
      expect(execute.attributes('disabled')).toBeUndefined()
      await wrapper.get('textarea').setValue('{"required":"value"}')
      await execute.trigger('click')
      await flushPromises()
      expect(executeApi.fetchDebugExecute).toHaveBeenCalledTimes(1)
    } finally {
      wrapper.unmount()
    }
  })

  it('keeps the newest A request loading when old A and B responses arrive after A/B/A switching', async () => {
    const oldA = deferredVersion()
    const oldB = deferredVersion()
    const newA = deferredVersion()
    flowApi.fetchFlows.mockResolvedValue({
      list: [
        { id: 'a-1', code: 'chain-a', publishedVersion: 2 },
        { id: 'b-1', code: 'chain-b', publishedVersion: 5 }
      ], total: 2
    })
    flowApi.fetchPublishedFlowContract
      .mockReturnValueOnce(oldA.promise)
      .mockReturnValueOnce(oldB.promise)
      .mockReturnValueOnce(newA.promise)
    const wrapper = mount(DebugPage, { global: { plugins: [ElementPlus] } })
    try {
      await flushPromises()
      await selectChain(wrapper, 'chain-a')
      await selectChain(wrapper, 'chain-b')
      await selectChain(wrapper, 'chain-a')
      oldA.resolve(contractWithInput('obsoleteA'))
      oldB.resolve(contractWithInput('obsoleteB'))
      await flushPromises()

      expect(wrapper.text()).toContain('正在加载输入字段')
      expect(wrapper.text()).not.toContain('obsoleteA')
      expect(wrapper.text()).not.toContain('obsoleteB')
      expect(wrapper.findAll('button').find(button => button.text().includes('执行试跑'))!.attributes('disabled')).toBeDefined()

      newA.resolve(contractWithInput('currentA'))
      await flushPromises()
      expect(wrapper.text()).toContain('currentA')
      expect(wrapper.text()).not.toContain('正在加载输入字段')
    } finally {
      wrapper.unmount()
    }
  })

  it('does not execute a newly selected chain with inputs validated before an unknown-outcome confirmation', async () => {
    executeApi.fetchDebugExecute.mockRejectedValue(Object.assign(new Error('timeout'), {
      isAxiosError: true, code: 'ECONNABORTED'
    }))
    let confirmExecution!: (value: MessageBoxData) => void
    const confirmation = new Promise<MessageBoxData>(resolve => { confirmExecution = resolve })
    const confirm = vi.spyOn(ElMessageBox, 'confirm').mockReturnValue(confirmation)
    const wrapper = mount(DebugPage, { global: { plugins: [ElementPlus] } })
    try {
      await flushPromises()
      await selectChain(wrapper, 'chain-a')
      const execute = wrapper.findAll('button').find(button => button.text().includes('执行试跑'))!
      await execute.trigger('click')
      await flushPromises()
      await execute.trigger('click')
      await flushPromises()
      expect(confirm).toHaveBeenCalledOnce()

      await selectChain(wrapper, 'chain-b')
      confirmExecution('confirm' as MessageBoxData)
      await flushPromises()
      expect(executeApi.fetchDebugExecute).toHaveBeenCalledTimes(1)
    } finally {
      wrapper.unmount()
      confirm.mockRestore()
    }
  })

  it('clears the contract when the chain selector emits an empty value', async () => {
    flowApi.fetchFlows.mockResolvedValue({
      list: [{ id: 'a-1', code: 'chain-a', publishedVersion: 2 }], total: 1
    })
    flowApi.fetchPublishedFlowContract.mockResolvedValue(contractWithInput('required'))
    const warning = vi.spyOn(ElMessage, 'warning')
    const wrapper = mount(DebugPage, { global: { plugins: [ElementPlus] } })
    try {
      await flushPromises()
      await selectChain(wrapper, 'chain-a')
      expect(wrapper.text()).toContain('required')
      wrapper.findComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', undefined)
      await flushPromises()
      expect(wrapper.text()).not.toContain('required')
      await wrapper.findAll('button').find(button => button.text().includes('执行试跑'))!.trigger('click')
      await flushPromises()
      expect(warning).toHaveBeenCalledWith('请选择业务流程')
      expect(executeApi.fetchDebugExecute).not.toHaveBeenCalled()
    } finally {
      wrapper.unmount()
      warning.mockRestore()
    }
  })
})
