/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import ElementPlus, { ElSelect } from 'element-plus'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { testSession } from '../fixtures/session'

const server = vi.hoisted(() => ({ fetchUsers: vi.fn(), fetchRoles: vi.fn(), fetchTenants: vi.fn(), saveUser: vi.fn() }))
vi.mock('@/api/system', async importOriginal => ({
  ...await importOriginal<typeof import('@/api/system')>(), ...server
}))
vi.mock('vue-router', () => ({ useRoute: () => ({ query: {} }) }))
import UsersPage from '@/views/system/UsersPage.vue'
import { useUserStore } from '@/store/modules/user'

beforeEach(() => {
  setActivePinia(createPinia())
  server.fetchUsers.mockReset().mockResolvedValue({ list: [{ tenantId: '1', tenantName: '平台空间', id: '12', username: 'business', displayName: '业务用户', enabled: true, mustChangePassword: false, authzRevision: 1, revision: 3, roleIds: ['3'] }], total: 1 })
  server.fetchRoles.mockReset().mockResolvedValue({ list: [{ tenantId: '1', id: '3', code: 'BUSINESS', name: '业务配置者', enabled: true, description: '', revision: 1, permissions: ['flow:read'] }], total: 1 })
  server.fetchTenants.mockResolvedValue([{ id: '1', name: '平台空间', enabled: true }])
  server.saveUser.mockReset()
})

describe('user administration', () => {
  it('resolves only page-referenced IDs in batches of at most 100', async () => {
    useUserStore().session = testSession({ permissions: ['system:user:read'] })
    server.fetchUsers.mockResolvedValue({ list: [
      { id: '1', roleIds: Array.from({ length: 100 }, (_, i) => String(i + 1)) },
      { id: '2', roleIds: ['100', '101'] }
    ], total: 2 })
    const wrapper = mount(UsersPage, { global: { plugins: [ElementPlus] } })
    await flushPromises()
    expect(server.fetchRoles).toHaveBeenCalledTimes(2)
    expect(server.fetchRoles.mock.calls[0]![0].ids.split(',')).toHaveLength(100)
    expect(server.fetchRoles.mock.calls[1]![0]).toEqual({ ids: '101', current: 1, size: 100 })
    wrapper.unmount()
  })
  it('loads only current users role labels and searches tenant roles remotely without losing the selection', async () => {
    useUserStore().session = testSession({ superAdmin: true })
    const wrapper = mount(UsersPage, { attachTo: document.body, global: { plugins: [ElementPlus] } })
    await flushPromises()
    expect(server.fetchRoles).toHaveBeenCalledWith(expect.objectContaining({ ids: '3', size: 100 }))
    expect(wrapper.text()).toContain('业务配置者')
    await wrapper.findAll('button').find(b => b.text() === '编辑')!.trigger('click'); await flushPromises()
    const select = wrapper.findAllComponents(ElSelect).find(s => s.props('multiple'))!
    expect(select.props('remote')).toBe(true)
    server.fetchRoles.mockResolvedValueOnce({ list: [], total: 0 })
    await select.props('remoteMethod')!('不存在'); await flushPromises()
    expect(server.fetchRoles).toHaveBeenLastCalledWith(expect.objectContaining({ tenantId: '1', keyword: '不存在', size: 50 }))
    expect(select.props('modelValue')).toEqual(['3'])
    expect(select.text()).toContain('业务配置者')
    wrapper.unmount()
  })
  it('ignores search responses from the previous tenant', async () => {
    useUserStore().session = testSession({ superAdmin: true })
    server.fetchTenants.mockResolvedValue([{ id: '1', name: '平台空间', enabled: true }, { id: '2', name: '其他空间', enabled: true }])
    const wrapper = mount(UsersPage, { attachTo: document.body, global: { plugins: [ElementPlus] } })
    await flushPromises()
    await wrapper.findAll('button').find(b => b.text() === '编辑')!.trigger('click'); await flushPromises()
    const selects = wrapper.findAllComponents(ElSelect), roles = selects.find(s => s.props('multiple'))!, tenant = selects.find(s => s.props('modelValue') === '1' && !s.props('multiple'))!
    let resolve!: (page: unknown) => void
    server.fetchRoles.mockReturnValueOnce(new Promise(done => { resolve = done }))
    const oldSearch = roles.props('remoteMethod')!('old')
    server.fetchRoles.mockResolvedValueOnce({ list: [{ tenantId: '2', id: '20', code: 'NEW', name: '新空间角色', enabled: true, permissions: [] }], total: 1 })
    tenant.vm.$emit('update:modelValue', '2'); tenant.vm.$emit('change', '2'); await flushPromises()
    resolve({ list: [{ tenantId: '1', id: '30', code: 'OLD', name: '旧搜索结果', enabled: true, permissions: [] }], total: 1 }); await oldSearch; await flushPromises()
    expect(roles.props('modelValue')).toEqual([])
    expect(document.body.textContent).not.toContain('旧搜索结果')
    expect(document.body.textContent).toContain('新空间角色')
    wrapper.unmount()
  })
  it('allows a reader to see users while omitting mutation controls', async () => {
    useUserStore().session = testSession({ permissions: ['system:user:read'] })
    const wrapper = mount(UsersPage, { global: { plugins: [ElementPlus] } })
    await flushPromises()
    expect(wrapper.text()).toContain('业务用户')
    const actions = wrapper.findAll('button').map(button => button.text())
    expect(actions).not.toContain('新增用户')
    expect(actions).not.toContain('重置密码')
    expect(actions).not.toContain('撤销会话')
    wrapper.unmount()
  })

  it('submits the chosen roles and preserves the draft on server rejection', async () => {
    useUserStore().session = testSession({ superAdmin: true })
    server.saveUser.mockRejectedValueOnce(new Error('记录已修改或删除，请刷新后重试'))
    const wrapper = mount(UsersPage, { attachTo: document.body, global: { plugins: [ElementPlus] } })
    await flushPromises()
    await wrapper.findAll('button').find(button => button.text() === '新增用户')!.trigger('click')
    await flushPromises()
    const inputs = document.querySelectorAll<HTMLInputElement>('.el-drawer input[maxlength="64"], .el-drawer input[maxlength="128"]')
    inputs[0]!.value = 'new-business'; inputs[0]!.dispatchEvent(new Event('input', { bubbles: true }))
    inputs[1]!.value = '新业务用户'; inputs[1]!.dispatchEvent(new Event('input', { bubbles: true }))
    const password = document.querySelector<HTMLInputElement>('input[autocomplete="new-password"]')!
    password.value = 'Strong-Temp!2026'; password.dispatchEvent(new Event('input', { bubbles: true }))
    wrapper.findAllComponents(ElSelect).find(select => select.props('multiple'))!.vm.$emit('update:modelValue', ['3'])
    document.querySelector('form')!.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }))
    await flushPromises()
    expect(server.saveUser).toHaveBeenCalledWith(undefined, expect.objectContaining({ username: 'new-business', roleIds: ['3'], password: 'Strong-Temp!2026' }))
    expect(document.body.textContent).toContain('请刷新后重试')
    expect(document.querySelector<HTMLInputElement>('.el-drawer input[maxlength="64"]')!.value).toBe('new-business')
    wrapper.unmount()
  })
})
