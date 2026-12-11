/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import ArtLineChart from '@/components/ArtLineChart.vue'

describe('ArtLineChart', () => {
  it('renders an accessible empty state without an svg', () => {
    const wrapper = mount(ArtLineChart, {
      props: { data: [], xAxisData: [] }
    })

    expect(wrapper.get('[data-testid="art-line-chart"]').attributes('aria-busy')).toBe('false')
    expect(wrapper.get('[data-testid="art-line-chart-empty"]').text()).toBe('暂无趋势数据')
    expect(wrapper.find('svg').exists()).toBe(false)
  })

  it('renders loading state without changing the fixed chart height', () => {
    const wrapper = mount(ArtLineChart, {
      props: {
        data: [{ name: '调用量', data: [3, 5, 4] }],
        xAxisData: ['00:00', '01:00', '02:00'],
        loading: true
      }
    })

    expect(wrapper.get('[data-testid="art-line-chart"]').attributes('aria-busy')).toBe('true')
    expect(wrapper.find('[data-testid="art-line-chart-loading"]').exists()).toBe(true)
    expect(wrapper.get('[data-testid="art-line-chart"]').attributes('style')).toContain('height:')
  })

  it('renders one path per named series with stable ordering', () => {
    const wrapper = mount(ArtLineChart, {
      props: {
        data: [
          { name: '调用量', data: [1, 4, 2] },
          { name: '成功率', data: [90, 95, 93] }
        ],
        xAxisData: ['A', 'B', 'C']
      }
    })

    expect(wrapper.get('svg').attributes('role')).toBe('img')
    expect(wrapper.findAll('[data-testid^="art-line-label-"]')).toHaveLength(3)
    expect(wrapper.findAll('[data-testid^="art-line-path-"]')).toHaveLength(2)
    expect(wrapper.get('svg').attributes('aria-label')).toContain('调用量')
    expect(wrapper.get('svg').attributes('aria-label')).toContain('成功率')
  })

  it('breaks lines and area fills at missing values while retaining real zeroes', () => {
    const wrapper = mount(ArtLineChart, {
      props: {
        data: [{ name: '成功率', data: [100, null, 0, 100, null, 50] }],
        xAxisData: ['A', 'B', 'C', 'D', 'E', 'F'],
        showAreaColor: true
      }
    })

    const paths = wrapper.findAll('polyline')
    expect(paths).toHaveLength(3)
    expect(paths.map(path => path.attributes('points')?.split(' ').length)).toEqual([1, 2, 1])
    expect(paths[1]?.attributes('points')).toBe('306,206 438,18')
    expect(wrapper.findAll('polygon')).toHaveLength(1)
    expect(wrapper.findAll('.art-line-chart__point')).toHaveLength(2)
  })

  it('accepts a leading missing numeric point and excludes invalid values from the scale', () => {
    const wrapper = mount(ArtLineChart, {
      props: { data: [{ name: '趋势', data: [null, 0, Number.NaN, 100, Infinity] }], xAxisData: ['A', 'B', 'C', 'D', 'E'] }
    })

    expect(wrapper.findAll('polyline').map(path => path.attributes('points')))
      .toEqual(['207,206', '537,18'])
    expect(wrapper.get('svg').html()).not.toContain('NaN')
    expect(wrapper.get('svg').html()).not.toContain('Infinity')
  })

  it('exposes every time and series value in a semantic table including gaps', () => {
    const wrapper = mount(ArtLineChart, {
      props: {
        data: [
          { name: '调用量', data: [10, 0, 20] },
          { name: '成功率 (%)', data: [100, null, 0] }
        ],
        xAxisData: ['2026-10-15 10:00', '2026-10-15 11:00', '2026-10-15 12:00']
      }
    })

    const table = wrapper.get('table')
    expect(table.attributes('aria-hidden')).toBeUndefined()
    expect(table.get('caption').text()).toContain('调用量、成功率 (%)')
    expect(table.findAll('thead th').map(cell => cell.text())).toEqual(['时间', '调用量', '成功率 (%)'])
    expect(table.findAll('tbody tr').map(row => row.findAll('th, td').map(cell => cell.text())))
      .toEqual([
        ['2026-10-15 10:00', '10', '100'],
        ['2026-10-15 11:00', '0', '无数据'],
        ['2026-10-15 12:00', '20', '0']
      ])
  })

  it('keeps an all-missing series readable without drawing a synthetic zero line', () => {
    const wrapper = mount(ArtLineChart, {
      props: { data: [{ name: '趋势', data: [null, null] }], xAxisData: ['A', 'B'] }
    })

    expect(wrapper.findAll('polyline')).toHaveLength(0)
    expect(wrapper.findAll('tbody td').map(cell => cell.text())).toEqual(['无数据', '无数据'])
  })
})
