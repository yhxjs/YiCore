/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { installTestSession } from '../../fixtures/session'
import ElementPlus, { ElMessageBox } from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const scriptApi = vi.hoisted(() => ({
  fetchAddScript: vi.fn(), fetchUpdateScript: vi.fn(), fetchPublishScript: vi.fn(),
  fetchScriptById: vi.fn(), fetchValidateScript: vi.fn()
}))
vi.mock('@/api/engine/script', () => scriptApi)
const route = vi.hoisted(() => ({ leave: undefined as (() => Promise<boolean>) | undefined }))
vi.mock('vue-router', () => ({ onBeforeRouteLeave: (handler: typeof route.leave) => { route.leave = handler } }))

import { useUserStore } from '@/store/modules/user'
import ScriptWorkbench from '@/views/engine/script/modules/script-workbench.vue'

async function pendingCreation() {
  let resolve!: (value: unknown) => void
  const promise = new Promise(done => { resolve = done })
  scriptApi.fetchAddScript.mockReturnValue(promise)
  const wrapper = mount(ScriptWorkbench, {
    props: { mode: 'add' }, global: { plugins: [ElementPlus] }
  })
  await flushPromises()
  await wrapper.get('input[aria-label="脚本 Code"]').setValue('orders')
  await wrapper.get('input[aria-label="脚本名称"]').setValue('订单')
  await wrapper.get('textarea').setValue('return 1')
  await wrapper.get('button[aria-label="创建脚本"]').trigger('click')
  await flushPromises()
  expect(scriptApi.fetchAddScript).toHaveBeenCalledWith({
    scriptCode: 'orders', scriptName: '订单', language: 'groovy', scriptData: 'return 1', enable: 1
  })
  return { wrapper, resolve }
}

describe('script workbench pending creation', () => {
  it('locks every editable field and the close action until creation completes', async () => {
    const { wrapper, resolve } = await pendingCreation()
    try {
      expect(wrapper.get('textarea').element.readOnly).toBe(true)
      const editor = wrapper.get('textarea')
      editor.element.setSelectionRange(0, 0)
      await editor.trigger('keydown', { key: 'Tab' })
      expect(editor.element.value).toBe('return 1')
      expect(scriptApi.fetchAddScript).toHaveBeenCalledTimes(1)
      expect(wrapper.get('input[aria-label="脚本 Code"]').attributes('disabled')).toBeDefined()
      expect(wrapper.get('input[aria-label="脚本名称"]').attributes('disabled')).toBeDefined()
      expect(wrapper.get('input[role="combobox"]').attributes('disabled')).toBeDefined()
      expect(wrapper.get('[role="switch"]').attributes('aria-disabled')).toBe('true')
      expect(wrapper.get('button[aria-label="返回脚本列表"]').attributes('disabled')).toBeDefined()
      await wrapper.get('button[aria-label="返回脚本列表"]').trigger('click')
      expect(wrapper.emitted('close')).toBeUndefined()

      resolve({ id: '7' })
      await flushPromises()
      expect(wrapper.emitted('success')).toHaveLength(1)
      expect(wrapper.emitted('close')).toHaveLength(1)
      expect(wrapper.get('textarea').element.readOnly).toBe(false)
    } finally {
      resolve({ id: '7' })
      await flushPromises()
      wrapper.unmount()
    }
  })
})

const script = { id: '7', permissions: ['script:read', 'script:edit'], scriptCode: 'orders', scriptName: '订单', language: 'groovy',
  scriptData: 'return 1', sourceHash: 'hash', draftVersionNo: 1, publishedVersionNo: 1, publishStatus: 'PUBLISHED' as const, enable: 1, version: 1 }
let wrapper: VueWrapper | undefined
beforeEach(() => {
  vi.clearAllMocks()
  installTestSession(['script:read', 'script:edit'])
  scriptApi.fetchScriptById.mockResolvedValue(script)
})
afterEach(() => { wrapper?.unmount(); wrapper = undefined; vi.restoreAllMocks() })
function browserExitBlocked() { const event = new Event('beforeunload', { cancelable: true }); window.dispatchEvent(event); return event.defaultPrevented }
async function start() {
  const pinia = installTestSession(['script:read', 'script:edit']), user = useUserStore(pinia)
  user.setUserInfo({ username: 'alice' })
  wrapper = mount(ScriptWorkbench, { props: { mode: 'edit', scriptData: script }, global: { plugins: [ElementPlus, pinia] } })
  await flushPromises()
  await wrapper.get('textarea').setValue('return 2')
  return user
}
describe('script workbench session exit protection', () => {
  it('keeps ordinary dirty exits protected and releases both exit paths when the session ends', async () => {
    const user = await start()
    const confirm = vi.spyOn(ElMessageBox, 'confirm').mockRejectedValue('cancel')
    expect(browserExitBlocked()).toBe(true)
    await wrapper!.get('button[aria-label="返回脚本列表"]').trigger('click'); await flushPromises()
    expect(confirm).toHaveBeenLastCalledWith('当前脚本有未保存修改，确认返回列表吗？', '放弃修改', expect.any(Object))
    expect(wrapper!.emitted('close')).toBeUndefined()
    expect(await route.leave!()).toBe(false)
    expect(confirm).toHaveBeenLastCalledWith('当前脚本有未保存修改，确认离开吗？', '放弃修改', expect.any(Object))
    user.expireSession()
    expect(browserExitBlocked()).toBe(false)
    expect(await route.leave!()).toBe(true)
    await wrapper!.get('button[aria-label="返回脚本列表"]').trigger('click'); await flushPromises()
    expect(wrapper!.emitted('close')).toHaveLength(1)
    expect(confirm).toHaveBeenCalledTimes(2)
  })
  it('releases an already pending leave decision when the session ends', async () => {
    const user = await start()
    let reject!: (reason: string) => void
    const confirm = vi.spyOn(ElMessageBox, 'confirm').mockImplementation(() => new Promise((_resolve, fail) => { reject = fail }))
    await wrapper!.get('button[aria-label="返回脚本列表"]').trigger('click')
    const pending = route.leave!()
    expect(confirm).toHaveBeenCalledOnce()
    user.expireSession()
    expect(await pending).toBe(true)
    reject('cancel'); await flushPromises()
    expect(wrapper!.emitted('close')).toHaveLength(1)
    expect(await route.leave!()).toBe(true)
    expect(browserExitBlocked()).toBe(false)
  })
  it('blocks an in-flight save for an active session but never blocks session expiry', async () => {
    const user = await start()
    let resolve!: () => void
    scriptApi.fetchUpdateScript.mockReturnValue(new Promise<void>(done => { resolve = done }))
    await wrapper!.get('button[aria-label="保存草稿"]').trigger('click'); await flushPromises()
    expect(scriptApi.fetchUpdateScript).toHaveBeenCalled()
    expect(await route.leave!()).toBe(false)
    expect(browserExitBlocked()).toBe(true)
    user.expireSession()
    expect(await route.leave!()).toBe(true)
    expect(browserExitBlocked()).toBe(false)
    resolve(); await flushPromises()
  })
})
