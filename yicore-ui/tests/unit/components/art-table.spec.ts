/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { h } from 'vue'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ArtTable from '@/components/ArtTable.vue'
import ArtTableHeader from '@/components/ArtTableHeader.vue'
import type { TableColumn } from '@/types/common/ui'

const mediaState = vi.hoisted(() => ({ mobile: false }))

vi.mock('@vueuse/core', async () => {
  const vue = await vi.importActual<typeof import('vue')>('vue')
  return {
    useMediaQuery: () => vue.computed(() => mediaState.mobile)
  }
})

beforeEach(() => {
  mediaState.mobile = false
})

describe('ArtTableHeader', () => {
  it('exposes named search and refresh controls while preserving events', async () => {
    const wrapper = mount(ArtTableHeader, {
      props: { showSearchBar: true, loading: false },
      global: { plugins: [ElementPlus] }
    })

    const search = wrapper.get('[aria-label="隐藏筛选条件"]')
    const refresh = wrapper.get('[aria-label="刷新列表"]')
    expect(search.attributes('aria-pressed')).toBe('true')

    await search.trigger('click')
    await refresh.trigger('click')

    expect(wrapper.emitted('update:showSearchBar')).toEqual([[false]])
    expect(wrapper.emitted('refresh')).toHaveLength(1)
  })

  it('shows zero and positive totals without changing toolbar events', async () => {
    const wrapper = mount(ArtTableHeader, {
      props: { total: 0, showSearchBar: true, loading: false },
      global: { plugins: [ElementPlus] }
    })

    expect(wrapper.get('.art-table-header__count').text()).toBe('共 0 条')
    await wrapper.setProps({ total: 23 })
    expect(wrapper.get('.art-table-header__count').text()).toBe('共 23 条')
  })
})

describe('ArtTable responsive rendering', () => {
  const editRow = vi.fn()
  const columns: TableColumn[] = [
    { prop: 'name', label: '名称' },
    {
      prop: 'status',
      label: '状态',
      formatter: ((row: { status: string }) => h('strong', row.status)) as TableColumn['formatter']
    },
    {
      prop: 'operation',
      label: '操作',
      formatter: ((row: { id: number }) => h(
        'button',
        {
          class: 'edit-row',
          'data-id': row.id,
          onClick: () => editRow(row.id)
        },
        '编辑'
      )) as TableColumn['formatter']
    }
  ]
  const roleColumns: TableColumn[] = [
    { prop: 'name', label: '名称', mobileRole: 'title' },
    {
      prop: 'enable',
      label: '状态',
      mobileRole: 'badge',
      formatter: ((row: { enable: number }) =>
        h('span', { class: 'status-badge' }, row.enable === 1 ? '启用' : '停用')) as TableColumn['formatter']
    },
    { prop: 'description', label: '描述', mobileRole: 'summary' },
    { prop: 'version', label: '版本', mobileRole: 'detail' },
    {
      prop: 'operation',
      label: '操作',
      mobileRole: 'operation',
      formatter: ((row: { id: number }) =>
        h('button', { class: 'role-edit', onClick: () => editRow(row.id) }, '编辑')) as TableColumn['formatter']
    }
  ]

  it('keeps Element Plus table rendering on desktop', () => {
    mediaState.mobile = false
    const wrapper = mount(ArtTable, {
      props: { data: [{ id: 1, name: 'Orders', status: '已启用' }], columns },
      global: { plugins: [ElementPlus] }
    })

    expect(wrapper.find('.el-table').exists()).toBe(true)
    expect(wrapper.find('[data-testid="mobile-table-list"]').exists()).toBe(false)
  })

  it('renders title, formatted metadata and operations as a mobile list', async () => {
    mediaState.mobile = true
    editRow.mockClear()
    const wrapper = mount(ArtTable, {
      props: { data: [{ id: 1, name: 'Orders', status: '已启用' }], columns },
      global: { plugins: [ElementPlus] }
    })

    const mobile = wrapper.get('[data-testid="mobile-table-list"]')
    expect(mobile.text()).toContain('Orders')
    expect(mobile.text()).toContain('状态')
    expect(mobile.find('strong').text()).toBe('已启用')
    expect(mobile.get('.edit-row').attributes('data-id')).toBe('1')
    await mobile.get('.edit-row').trigger('click')
    expect(editRow).toHaveBeenCalledWith(1)
  })

  it('groups explicit mobile roles without changing cell renderers', async () => {
    mediaState.mobile = true
    editRow.mockClear()
    const wrapper = mount(ArtTable, {
      props: {
        data: [{ id: 7, name: 'Orders', enable: 1, description: '订单处理规则', version: 'v7' }],
        columns: roleColumns
      },
      global: { plugins: [ElementPlus] }
    })

    expect(wrapper.get('.art-table__mobile-title').text()).toBe('Orders')
    expect(wrapper.get('.art-table__mobile-badges').text()).toBe('启用')
    expect(wrapper.get('.art-table__mobile-summary').text()).toBe('订单处理规则')
    expect(wrapper.get('.art-table__mobile-details').text()).toContain('版本')
    expect(wrapper.get('.art-table__mobile-details').text()).toContain('v7')
    expect(wrapper.get('.art-table__mobile-details').text()).not.toContain('描述')
    await wrapper.get('.role-edit').trigger('click')
    expect(editRow).toHaveBeenCalledWith(7)
  })

  it('reuses named cell slots in mobile mode', () => {
    mediaState.mobile = true
    const wrapper = mount(ArtTable, {
      props: {
        data: [{ id: 1, name: 'Orders' }],
        columns: [{ prop: 'name', label: '名称', useSlot: true }]
      },
      slots: {
        name: ({ value }: { value: unknown }) => h('span', { class: 'slot-name' }, `slot:${String(value)}`)
      },
      global: { plugins: [ElementPlus] }
    })

    expect(wrapper.get('.slot-name').text()).toBe('slot:Orders')
  })

  it('preserves pagination event names', () => {
    mediaState.mobile = false
    const wrapper = mount(ArtTable, {
      props: {
        data: [{ id: 1, name: 'Orders' }],
        columns,
        pagination: { current: 1, size: 10, total: 20 }
      },
      global: { plugins: [ElementPlus] }
    })

    const pagination = wrapper.getComponent({ name: 'ElPagination' })
    expect(wrapper.get('input[aria-label="每页条数"]').attributes('role')).toBe('combobox')
    wrapper.getComponent({ name: 'ElSelect' }).vm.$emit('change', 20)
    pagination.vm.$emit('current-change', 2)

    expect(wrapper.emitted('pagination:size-change')).toEqual([[20]])
    expect(wrapper.emitted('pagination:current-change')).toEqual([[2]])
  })

  it('renders an explicit empty state on mobile', () => {
    mediaState.mobile = true
    const wrapper = mount(ArtTable, {
      props: { data: [], columns },
      global: { plugins: [ElementPlus] }
    })

    expect(wrapper.get('.el-empty__description').text()).toBe('暂无数据')
  })

  it.each([
    { viewport: 'desktop', mobile: false },
    { viewport: 'mobile', mobile: true }
  ])('renders a retryable error instead of an empty state on $viewport', async ({ mobile }) => {
    mediaState.mobile = mobile
    const wrapper = mount(ArtTable, {
      props: {
        data: [],
        columns,
        error: '请求失败，请稍后重试'
      },
      global: { plugins: [ElementPlus] }
    })

    const errorState = wrapper.find('[role="alert"]')
    expect(errorState.exists()).toBe(true)
    expect(errorState.text()).toContain('列表加载失败')
    expect(errorState.text()).toContain('请求失败，请稍后重试')
    expect(wrapper.text()).not.toContain('暂无数据')

    await errorState.get('button').trigger('click')
    expect(wrapper.emitted('retry')).toHaveLength(1)
  })
})
