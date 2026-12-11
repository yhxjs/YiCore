/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus, { ElMessageBox } from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { installTestSession } from '../fixtures/session'
import { useUserStore } from '@/store/modules/user'
import { emptyFlow } from '@/views/engine/flow/flow-model'
import type { BusinessFlowDocument, FlowDraft } from '@/types/engine/business-flow'

const server = vi.hoisted(() => ({
  fetchFlow: vi.fn(), fetchComponentDraft: vi.fn(), fetchOperations: vi.fn(), fetchBusinessComponentContract: vi.fn(),
  fetchOperationContract: vi.fn(), fetchBusinessComponentVersions: vi.fn(), fetchOperationVersions: vi.fn(),
  restoreFlow: vi.fn(), fetchFlowVersions: vi.fn(), fetchFlowDeployments: vi.fn(), saveFlow: vi.fn()
}))
const route = vi.hoisted(() => ({ leave: undefined as (() => Promise<boolean>) | undefined }))
vi.mock('@/api/engine/business-flow', () => server)
vi.mock('@/api/engine/business-component', () => server)
vi.mock('@/api/engine/data-access', () => server)
vi.mock('vue-router', () => ({ useRouter: () => ({ push: vi.fn() }), onBeforeRouteLeave: (handler: typeof route.leave) => { route.leave = handler } }))
vi.mock('@/views/engine/flow/FlowCanvas.vue', () => ({ default: {
  props: ['modelValue'], emits: ['selectNode'], template: '<div><button v-for="node in modelValue.nodes" :key="node.id" :data-node="node.id" @click="$emit(\'selectNode\', node.id)">{{ node.name }}</button></div>'
} }))
import FlowEditor from '@/views/engine/flow/FlowEditor.vue'

let wrapper: VueWrapper | undefined
const permissions = ['flow:edit', 'flow:read', 'datasource:read', 'component:edit', 'component:implementation:read']
const schema = { type: 'object' as const, properties: { argument: { type: 'string' as const, title: '引用参数' } } }
function contract(code: string) { return { id: code, code, version: 1, name: code, inputSchema: schema, outputSchema: schema, permissions: ['component:use', 'datasource:use'] } }
function documentWith(code: string, kind: 'COMPONENT' | 'DATA' = 'COMPONENT') {
  const document = emptyFlow()
  document.nodes.push({ id: 'reference', kind, name: code, x: 100, y: 100, inputs: {},
    ...(kind === 'COMPONENT' ? { componentCode: code, componentVersion: 1 } : { operationCode: code, operationVersion: 1 }) })
  return document
}
function draft(document = emptyFlow()): FlowDraft {
  return { id: '1', code: 'flow', name: '流程', revision: 1, documentHash: 'hash', document, diagnostics: [], validation: null, publishedVersion: null, permissions }
}
function deferred<T>() { let resolve!: (value: T) => void, reject!: (error: Error) => void; const promise = new Promise<T>((done, fail) => { resolve = done; reject = fail }); return { promise, resolve, reject } }
async function start(component = false) {
  const pinia = installTestSession(permissions)
  const user = useUserStore(pinia); user.setUserInfo({ username: 'alice' })
  wrapper = mount(FlowEditor, { props: { id: '1', component }, global: { plugins: [ElementPlus, pinia], stubs: {
    RulePalette: true, FlowMinimap: true, SchemaDefinitionEditor: true, FlowNodeBindings: true, SchemaSummary: true,
    FlowPreviewPanel: true, FlowRegressionPanel: true, FlowExtractionPanel: true, FlowComponentPicker: true,
    ComponentLifecyclePanel: true, ElSelect: true, ElDropdown: { template: '<div><slot /></div>' }, teleport: true, transition: false
  } } })
  await flushPromises()
  return user
}
function button(label: string) { return wrapper!.findAll('button').find(item => item.text() === label)! }
async function importDocument(document: BusinessFlowDocument) {
  await button('JSON 协议').trigger('click')
  await flushPromises()
  await wrapper!.get('textarea[aria-label="规则 JSON"]').setValue(JSON.stringify(document))
  await button('应用 JSON 到画布').trigger('click'); await flushPromises()
}
function browserExitBlocked() { const event = new Event('beforeunload', { cancelable: true }); window.dispatchEvent(event); return event.defaultPrevented }
beforeEach(() => {
  vi.clearAllMocks()
  server.fetchFlow.mockResolvedValue(draft())
  server.fetchComponentDraft.mockResolvedValue({ id: '1', revision: 1, draft: { code: 'component', name: '组件', description: '', category: '', document: emptyFlow() }, rules: { revision: 1, documentHash: 'hash', diagnostics: [], validation: null }, permissions })
  server.fetchOperations.mockResolvedValue({ list: [], total: 0, current: 1, size: 30 })
  server.fetchFlowDeployments.mockResolvedValue([])
  server.fetchBusinessComponentContract.mockImplementation(async (code: string) => contract(code))
  server.fetchOperationContract.mockImplementation(async (code: string) => contract(code))
  server.fetchBusinessComponentVersions.mockResolvedValue([]); server.fetchOperationVersions.mockResolvedValue([])
})
afterEach(() => { wrapper?.unmount(); wrapper = undefined; vi.restoreAllMocks() })

describe('flow editor imported reference contracts', () => {
  it.each(['COMPONENT', 'DATA'] as const)('loads an imported %s and renders its bindings', async kind => {
    await start(); await importDocument(documentWith('new_reference', kind))
    await wrapper!.get('[data-node="reference"]').trigger('click'); await flushPromises()
    const fetch = kind === 'COMPONENT' ? server.fetchBusinessComponentContract : server.fetchOperationContract
    expect(fetch).toHaveBeenCalledWith('new_reference', 1, expect.any(AbortSignal))
    expect(wrapper!.getComponent({ name: 'FlowNodeBindings' }).props('schema')).toEqual(schema)
    expect(wrapper!.text()).not.toContain('当前组件版本不可用或无权查看')
  })
  it.each(['COMPONENT', 'DATA'] as const)('preserves the imported %s on failure and can retry loading it', async kind => {
    await start()
    const fetch = kind === 'COMPONENT' ? server.fetchBusinessComponentContract : server.fetchOperationContract
    fetch.mockRejectedValueOnce(new Error('unavailable'))
    await importDocument(documentWith('recoverable', kind))
    expect(wrapper!.text()).toContain('部分引用的组件或数据操作版本加载失败')
    expect(wrapper!.get('[data-node="reference"]').text()).toBe('recoverable')
    await button('重新加载引用字段').trigger('click'); await flushPromises()
    await wrapper!.get('[data-node="reference"]').trigger('click'); await flushPromises()
    expect(wrapper!.getComponent({ name: 'FlowNodeBindings' }).props('schema')).toEqual(schema)
    expect(wrapper!.text()).not.toContain('部分引用的组件或数据操作版本加载失败')
  })
  it('ignores an older failed import after a newer document has loaded', async () => {
    await start()
    const old = deferred<ReturnType<typeof contract>>()
    server.fetchBusinessComponentContract.mockReturnValueOnce(old.promise)
    await importDocument(documentWith('old'))
    const signal: AbortSignal = server.fetchBusinessComponentContract.mock.calls[0]![2]
    await importDocument(documentWith('new'))
    expect(signal.aborted).toBe(true)
    old.reject(new Error('old failure')); await flushPromises()
    await wrapper!.get('[data-node="reference"]').trigger('click'); await flushPromises()
    expect(wrapper!.text()).not.toContain('部分引用的组件或数据操作版本加载失败')
    expect(wrapper!.get('[data-node="reference"]').text()).toBe('new')
    expect(wrapper!.getComponent({ name: 'FlowNodeBindings' }).props('schema')).toEqual(schema)
  })
  it('invalidates in-flight import contracts on undo and reloads them on redo', async () => {
    await start()
    const pending = deferred<ReturnType<typeof contract>>()
    server.fetchBusinessComponentContract.mockReturnValueOnce(pending.promise)
    await importDocument(documentWith('undoable'))
    const signal: AbortSignal = server.fetchBusinessComponentContract.mock.calls[0]![2]
    await button('撤销').trigger('click'); await flushPromises()
    expect(signal.aborted).toBe(true)
    pending.reject(new Error('stale')); await flushPromises()
    expect(wrapper!.text()).not.toContain('部分引用的组件或数据操作版本加载失败')
    await button('重做').trigger('click'); await flushPromises()
    await wrapper!.get('[data-node="reference"]').trigger('click'); await flushPromises()
    expect(wrapper!.getComponent({ name: 'FlowNodeBindings' }).props('schema')).toEqual(schema)
  })
  it('does not replace a newer contract with a late successful response for the same reference', async () => {
    await start()
    const old = deferred<ReturnType<typeof contract>>()
    server.fetchBusinessComponentContract.mockReturnValueOnce(old.promise)
    await importDocument(documentWith('same'))
    await wrapper!.get('[data-node="reference"]').trigger('click'); await flushPromises()
    expect(wrapper!.text()).toContain('正在加载引用字段')
    expect(wrapper!.text()).not.toContain('当前组件版本不可用或无权查看')
    await importDocument(documentWith('same'))
    old.resolve({ ...contract('same'), inputSchema: { type: 'object', properties: { argument: { type: 'string', title: '旧响应' } } } })
    await flushPromises()
    await wrapper!.get('[data-node="reference"]').trigger('click'); await flushPromises()
    expect(wrapper!.getComponent({ name: 'FlowNodeBindings' }).props('schema')).toEqual(schema)
  })
  it('aborts imported contract requests when the editor unmounts', async () => {
    await start()
    const pending = deferred<ReturnType<typeof contract>>()
    server.fetchBusinessComponentContract.mockReturnValueOnce(pending.promise)
    await importDocument(documentWith('unmounted'))
    const signal: AbortSignal = server.fetchBusinessComponentContract.mock.calls[0]![2]
    wrapper!.unmount(); wrapper = undefined
    expect(signal.aborted).toBe(true)
    pending.reject(new Error('after unmount')); await flushPromises()
  })
  it('hydrates a server-restored historical document', async () => {
    server.fetchFlowVersions.mockResolvedValue([{ version: 1, name: '历史', documentHash: 'old', published: false }])
    await start()
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue(Object.assign('confirm' as const, { value: '', action: 'confirm' as const }))
    await button('历史版本').trigger('click'); await flushPromises()
    server.fetchFlow.mockResolvedValue(draft(documentWith('restored')))
    await button('恢复为草稿').trigger('click'); await flushPromises()
    expect(server.restoreFlow).toHaveBeenCalled()
    expect(server.fetchBusinessComponentContract).toHaveBeenCalledWith('restored', 1, expect.any(AbortSignal))
  })
})

describe('mounted flow and component session exit protection', () => {
  it.each([false, true])('releases dirty content after session expiry (component=%s)', async component => {
    const user = await start(component)
    await button('编辑信息').trigger('click'); await flushPromises()
    await wrapper!.get(`input[aria-label="${component ? '组件' : '流程'}名称"]`).setValue('未保存名称')
    await button('确定').trigger('click'); await flushPromises()
    expect(browserExitBlocked()).toBe(true)
    user.expireSession()
    expect(browserExitBlocked()).toBe(false)
    expect(await route.leave!()).toBe(true)
  })
})

it('rejects malformed persisted schemas before opening the editor', async () => {
  const invalid = emptyFlow()
  invalid.inputSchema = { type: 'object', properties: { rows: { type: 'array' } } }
  server.fetchFlow.mockResolvedValue(draft(invalid))
  await start()
  expect(wrapper!.text()).toContain('加载失败')
  expect(wrapper!.findAll('button').some(item => item.text() === '保存草稿')).toBe(false)
})
