/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus, { ElInput, ElPagination, ElSelect } from 'element-plus'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { installTestSession } from '../fixtures/session'
const server = vi.hoisted(() => ({ fetchRoles: vi.fn(), fetchPermissions: vi.fn(), fetchPermissionMenus: vi.fn(), fetchTenants: vi.fn(), fetchResourceGrants: vi.fn() }))
vi.mock('@/api/system', async original => ({ ...await original<typeof import('@/api/system')>(), ...server }))
import RolesPage from '@/views/system/RolesPage.vue'
import GrantsPage from '@/views/system/GrantsPage.vue'
const role = { tenantId: '1', id: '3', code: 'BUSINESS', name: '业务角色', enabled: true, revision: 1, permissions: ['flow:read'] }
beforeEach(() => {
  server.fetchRoles.mockReset().mockResolvedValue({ list: [role], total: 501 })
  server.fetchPermissions.mockResolvedValue([]); server.fetchPermissionMenus.mockResolvedValue([]); server.fetchTenants.mockResolvedValue([]); server.fetchResourceGrants.mockResolvedValue([])
})
describe('bounded role queries', () => {
  it('keeps initial role-query errors visible when loading grants', async () => {
    server.fetchRoles.mockRejectedValue(new Error('offline'))
    const wrapper = mount(GrantsPage, { global: { plugins: [ElementPlus, installTestSession([], { superAdmin: true })] } })
    await flushPromises()
    expect(wrapper.text()).toContain('加载失败')
    wrapper.unmount()
  })
  it('paginates and resets the role list when searching', async () => {
    const wrapper = mount(RolesPage, { global: { plugins: [ElementPlus, installTestSession([], { superAdmin: true })] } })
    await flushPromises()
    expect(server.fetchRoles).toHaveBeenLastCalledWith(expect.objectContaining({ current: 1, size: 20 }))
    expect(wrapper.text()).toContain('业务角色')
    const pagination = wrapper.getComponent(ElPagination)
    pagination.vm.$emit('update:current-page', 2); pagination.vm.$emit('current-change', 2); await flushPromises()
    expect(server.fetchRoles).toHaveBeenLastCalledWith(expect.objectContaining({ current: 2, size: 20 }))
    await wrapper.getComponent(ElInput).setValue('目标'); await wrapper.get('input[aria-label="搜索角色"]').trigger('keyup.enter'); await flushPromises()
    expect(server.fetchRoles).toHaveBeenLastCalledWith(expect.objectContaining({ keyword: '目标', current: 1, size: 20 }))
    wrapper.unmount()
  })
  it('preserves the selected grant role while searching a bounded remote list', async () => {
    const wrapper = mount(GrantsPage, { global: { plugins: [ElementPlus, installTestSession([], { superAdmin: true })] } })
    await flushPromises()
    const select = wrapper.getComponent(ElSelect)
    expect(select.props('remote')).toBe(true)
    select.vm.$emit('update:modelValue', '3'); select.vm.$emit('change', '3'); await flushPromises()
    server.fetchRoles.mockResolvedValue({ list: [], total: 0 })
    await select.props('remoteMethod')!('not found'); await flushPromises()
    expect(server.fetchRoles).toHaveBeenLastCalledWith(expect.objectContaining({ keyword: 'not found', current: 1, size: 50 }))
    expect(select.props('modelValue')).toBe('3')
    expect(wrapper.findAll('button').find(b => b.text() === '新增资源授权')!.attributes('disabled')).toBeUndefined()
    wrapper.unmount()
  })
})
