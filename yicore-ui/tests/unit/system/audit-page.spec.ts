/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const server = vi.hoisted(() => ({ fetchAudit: vi.fn() }))
vi.mock('@/api/system', () => server)
import AuditPage from '@/views/system/AuditPage.vue'

beforeEach(() => server.fetchAudit.mockReset().mockResolvedValue({ list: [], total: 0 }))

describe('audit date range', () => {
  it('requests a bounded default range with explicit timezone', async () => {
    const wrapper = mount(AuditPage, { global: { plugins: [ElementPlus] } })
    await flushPromises()
    const params = server.fetchAudit.mock.calls[0]![0]
    expect(params.from).toMatch(/Z$/)
    expect(params.until).toMatch(/Z$/)
    const duration = new Date(params.until).getTime() - new Date(params.from).getTime()
    expect(duration).toBeGreaterThanOrEqual(30 * 86_400_000)
    expect(duration).toBeLessThanOrEqual(31 * 86_400_000)
    wrapper.unmount()
  })

  it('queries historical dates and rejects invalid or excessive ranges before calling the server', async () => {
    const wrapper = mount(AuditPage, { global: { plugins: [ElementPlus] } })
    await flushPromises()
    const start = wrapper.get('input[aria-label="审计开始时间"]')
    const end = wrapper.get('input[aria-label="审计结束时间"]')
    const search = wrapper.findAll('button').find(button => button.text() === '查询')!
    await start.setValue('2026-01-01T12:00')
    await end.setValue('2026-01-03T12:00')
    await search.trigger('click'); await flushPromises()
    expect(server.fetchAudit).toHaveBeenLastCalledWith(expect.objectContaining({
      from: new Date('2026-01-01T12:00').toISOString(), until: new Date('2026-01-03T12:00').toISOString(), current: 1
    }))
    const count = server.fetchAudit.mock.calls.length
    await end.setValue('2026-03-01T12:00')
    await search.trigger('click'); await flushPromises()
    expect(wrapper.text()).toContain('每次最多查询 31 天')
    expect(server.fetchAudit).toHaveBeenCalledTimes(count)
    await start.setValue('')
    await search.trigger('click'); await flushPromises()
    expect(server.fetchAudit).toHaveBeenCalledTimes(count)
    wrapper.unmount()
  })
})
