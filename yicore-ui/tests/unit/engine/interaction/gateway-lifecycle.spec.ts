/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus, { ElDialog, ElMessageBox, ElTabs } from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { installTestSession } from '../../fixtures/session'
import { useUserStore } from '@/store/modules/user'
const state = vi.hoisted(() => ({ guards: [] as Array<() => Promise<boolean>>, create: vi.fn(), rotate: vi.fn(), list: vi.fn(), session: vi.fn() }))
vi.mock('@/api/system', async original => ({ ...await original<typeof import('@/api/system')>(), fetchSession: state.session }))
vi.mock('vue-router', () => ({ onBeforeRouteLeave: (guard: () => Promise<boolean>) => state.guards.push(guard) }))
vi.mock('@/api/engine/gateway', () => ({ createGatewayProvider: state.create, rotateGatewayCredential: state.rotate, fetchGatewayProviders: state.list, updateGatewayProvider: vi.fn() }))
vi.mock('@/api/engine/interaction-config', () => ({ fetchInteractionConsumers: vi.fn().mockResolvedValue({ list: [], total: 0 }), fetchGlobalInteractionKeys: vi.fn().mockResolvedValue([]) }))
import Page from '@/views/engine/interaction/index.vue'
import Panel from '@/views/engine/interaction/GatewayProvidersPanel.vue'
const credential = { id: 1, accessKey: 'test-access', secret: 'one-time-test-secret' }
function deferred<T>() { let resolve!: (value: T) => void; const promise = new Promise<T>(done => { resolve = done }); return { resolve, promise } }
beforeEach(() => { state.guards = []; state.create.mockReset(); state.rotate.mockReset(); state.list.mockReset().mockResolvedValue({ list: [], total: 0 }) })
afterEach(() => vi.restoreAllMocks())
async function setup() {
  const wrapper = mount(Page, { attachTo: document.body, global: { plugins: [ElementPlus, installTestSession(['interaction:read', 'interaction:manage'])] } })
  await flushPromises()
  await wrapper.get('[id$="tab-gateways"]').trigger('click'); await flushPromises()
  return wrapper
}
describe('gateway credential lifecycle', () => {
  it.each(['pending', 'displayed'])('retains %s credentials across a transient real loadSession failure and recovery', async stage => {
    const pending = deferred<typeof credential>(); state.create.mockReturnValue(pending.promise)
    const wrapper = await setup(), user = useUserStore(), session = user.session!
    await wrapper.findAll('button').find(b => b.text() === '新建注册方')!.trigger('click'); await flushPromises()
    for (const [label, value] of [['网关名称', '测试网关'], ['网关标识', 'test']]) {
      const input = document.querySelector<HTMLInputElement>(`input[aria-label="${label}"]`)!
      input.value = value!; input.dispatchEvent(new Event('input', { bubbles: true }))
    }
    await flushPromises()
    Array.from(document.querySelectorAll('button')).find(b => b.textContent?.trim() === '保存配置')!.click(); await flushPromises()
    if (stage === 'displayed') { pending.resolve(credential); await flushPromises() }
    state.session.mockRejectedValueOnce(new Error('temporary 503'))
    await expect(user.loadSession()).rejects.toThrow('temporary 503')
    expect(user.session).toBeNull(); expect(Object.keys(user.info).length).toBeGreaterThan(0)
    if (stage === 'pending') { pending.resolve(credential); await flushPromises() }
    expect(document.querySelector<HTMLInputElement>('input[aria-label="Secret"]')?.value).toBe(credential.secret)
    state.session.mockResolvedValueOnce({ ...session }); await user.loadSession(); await flushPromises()
    expect(document.querySelector<HTMLInputElement>('input[aria-label="Secret"]')?.value).toBe(credential.secret)
    expect(await state.guards.at(-1)!()).toBe(false)
    wrapper.unmount()
  })
  it('blocks tab, dialog, route and browser exits until the returned credential is acknowledged', async () => {
    const pending = deferred<typeof credential>(); state.create.mockReturnValue(pending.promise)
    const wrapper = await setup()
    await wrapper.findAll('button').find(b => b.text() === '新建注册方')!.trigger('click'); await flushPromises()
    for (const [label, value] of [['网关名称', '测试网关'], ['网关标识', 'test']]) {
      const input = document.querySelector<HTMLInputElement>(`input[aria-label="${label}"]`)!
      input.value = value!; input.dispatchEvent(new Event('input', { bubbles: true }))
    }
    await flushPromises()
    const save = Array.from(document.querySelectorAll('button')).find(b => b.textContent?.trim() === '保存配置')!; save.click(); await flushPromises()
    expect(state.create).toHaveBeenCalledTimes(1)
    const panel = wrapper.getComponent(Panel), dialog = panel.findAllComponents(ElDialog)[0]!
    const closed = vi.fn()
    await dialog.props('beforeClose')!(closed)
    expect(closed).not.toHaveBeenCalled()
    await dialog.find('.el-dialog__headerbtn').trigger('click'); await flushPromises()
    expect(dialog.props('modelValue')).toBe(true)
    await wrapper.get('[id$="tab-consumers"]').trigger('click'); await flushPromises()
    expect(wrapper.getComponent(ElTabs).props('modelValue')).toBe('gateways')
    expect(await state.guards.at(-1)!()).toBe(false)
    const unload = new Event('beforeunload', { cancelable: true }); window.dispatchEvent(unload); expect(unload.defaultPrevented).toBe(true)
    // Route authentication can refresh this object while a protected navigation is rejected.
    useUserStore().session = { ...useUserStore().session! }
    pending.resolve(credential); await flushPromises()
    expect(document.querySelector<HTMLInputElement>('input[aria-label="Secret"]')?.value).toBe(credential.secret)
    await wrapper.get('[id$="tab-consumers"]').trigger('click'); await flushPromises()
    expect(wrapper.getComponent(ElTabs).props('modelValue')).toBe('gateways')
    Array.from(document.querySelectorAll('button')).find(b => b.textContent?.trim() === '已保存凭证')!.click(); await flushPromises()
    await wrapper.get('[id$="tab-consumers"]').trigger('click'); await flushPromises()
    expect(wrapper.getComponent(ElTabs).props('modelValue')).toBe('consumers')
    wrapper.unmount()
  })
  it('protects the confirmation interval and never rotates after the session has ended', async () => {
    state.list.mockResolvedValue({ list: [{ id: 1, code: 'test', name: '测试', description: '', enabled: true, accessKey: 'access', actions: [], instances: [] }], total: 1 })
    const confirm = deferred<void>(), spy = vi.spyOn(ElMessageBox, 'confirm').mockReturnValue(confirm.promise.then(() => Object.assign('confirm' as const, { value: '', action: 'confirm' as const })))
    const wrapper = await setup()
    await wrapper.findAll('button').find(b => b.text() === '配置与鉴权')!.trigger('click'); await flushPromises()
    Array.from(document.querySelectorAll('button')).find(b => b.textContent?.trim() === '重置接入密钥')!.click(); await flushPromises()
    await wrapper.get('[id$="tab-consumers"]').trigger('click'); await flushPromises()
    expect(wrapper.getComponent(ElTabs).props('modelValue')).toBe('gateways')
    useUserStore().session = null; useUserStore().info = {}; await flushPromises()
    expect(await state.guards.at(-1)!()).toBe(true)
    confirm.resolve(); await flushPromises(); expect(state.rotate).not.toHaveBeenCalled()
    wrapper.unmount(); spy.mockRestore()
  })
  it('returns to normal navigation after cancelling rotation without issuing a write', async () => {
    state.list.mockResolvedValue({ list: [{ id: 1, code: 'test', name: '测试', description: '', enabled: true, accessKey: 'access', actions: [], instances: [] }], total: 1 })
    vi.spyOn(ElMessageBox, 'confirm').mockRejectedValue('cancel')
    const wrapper = await setup()
    await wrapper.findAll('button').find(b => b.text() === '配置与鉴权')!.trigger('click'); await flushPromises()
    Array.from(document.querySelectorAll('button')).find(b => b.textContent?.trim() === '重置接入密钥')!.click(); await flushPromises()
    expect(state.rotate).not.toHaveBeenCalled()
    await wrapper.get('[id$="tab-consumers"]').trigger('click'); await flushPromises()
    expect(wrapper.getComponent(ElTabs).props('modelValue')).toBe('consumers')
    wrapper.unmount()
  })
  it('retains a completed rotation until acknowledgement and clears the secret on session expiry', async () => {
    state.list.mockResolvedValue({ list: [{ id: 1, code: 'test', name: '测试', description: '', enabled: true, accessKey: 'access', actions: [], instances: [] }], total: 1 })
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue(Object.assign('confirm' as const, { value: '', action: 'confirm' as const }))
    const pending = deferred<typeof credential>(); state.rotate.mockReturnValue(pending.promise)
    const wrapper = await setup()
    await wrapper.findAll('button').find(b => b.text() === '配置与鉴权')!.trigger('click'); await flushPromises()
    Array.from(document.querySelectorAll('button')).find(b => b.textContent?.trim() === '重置接入密钥')!.click(); await flushPromises()
    expect(state.rotate).toHaveBeenCalledWith(1)
    await wrapper.get('[id$="tab-consumers"]').trigger('click'); await flushPromises()
    expect(wrapper.getComponent(ElTabs).props('modelValue')).toBe('gateways')
    pending.resolve(credential); await flushPromises()
    expect(document.querySelector<HTMLInputElement>('input[aria-label="Secret"]')?.value).toBe(credential.secret)
    expect(await state.guards.at(-1)!()).toBe(false)
    useUserStore().expireSession(); await flushPromises()
    expect(document.querySelector<HTMLInputElement>('input[aria-label="Secret"]')?.value).not.toBe(credential.secret)
    expect(await state.guards.at(-1)!()).toBe(true)
    wrapper.unmount()
  })
})
