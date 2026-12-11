/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { defineComponent, nextTick, type Ref } from 'vue'
import { mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'

import { useTable } from '@/hooks/core/useTable'
import type { PageResult } from '@/types/common/response'

interface Row {
  id: number
}

interface PendingRequest {
  signal?: AbortSignal
  resolve: (value: PageResult<Row>) => void
  reject: (reason?: unknown) => void
}

function createHarness() {
  const pending: PendingRequest[] = []
  const apiFn = vi.fn((_params: { current?: number; size?: number }, signal: AbortSignal) =>
    new Promise<PageResult<Row>>((resolve, reject) => {
      signal?.addEventListener(
        'abort',
        () => reject(new DOMException('Request aborted', 'AbortError')),
        { once: true }
      )
      pending.push({ signal, resolve, reject })
    })
  )
  let table: {
    data: Ref<Row[]>
    loading: Ref<boolean>
    error?: Ref<string | null>
    refreshData: () => Promise<PageResult<Row> | undefined>
    retry?: () => Promise<PageResult<Row> | undefined>
  }

  const Harness = defineComponent({
    setup() {
      table = useTable<Row>({
        core: {
          apiFn,
          columnsFactory: () => []
        }
      })
      return {}
    },
    template: '<div />'
  })

  const wrapper = mount(Harness)
  return {
    wrapper,
    pending,
    get table() {
      return table!
    }
  }
}

describe('useTable request lifecycle', () => {
  it('aborts the previous network request without clearing newer loading state', async () => {
    const harness = createHarness()
    await nextTick()

    const first = harness.pending[0]!
    const refresh = harness.table.refreshData()
    await nextTick()
    const second = harness.pending[1]!

    expect(first.signal).toBeInstanceOf(AbortSignal)
    expect(second.signal).toBeInstanceOf(AbortSignal)
    expect(first.signal?.aborted).toBe(true)
    expect(second.signal?.aborted).toBe(false)
    expect(harness.table.loading.value).toBe(true)

    second.resolve({ list: [{ id: 2 }], total: 1, current: 1, size: 10, pages: 1 })
    await refresh

    expect(harness.table.data.value).toEqual([{ id: 2 }])
    expect(harness.table.loading.value).toBe(false)
    harness.wrapper.unmount()
  })

  it('aborts the active network request when the component unmounts', async () => {
    const harness = createHarness()
    await nextTick()
    const active = harness.pending[0]!

    harness.wrapper.unmount()

    expect(active.signal?.aborted).toBe(true)
  })

  it('keeps the last successful rows and exposes a retryable error', async () => {
    const harness = createHarness()
    await nextTick()

    harness.pending[0]!.resolve({ list: [{ id: 1 }], total: 1, current: 1, size: 10, pages: 1 })
    await vi.waitFor(() => expect(harness.table.data.value).toEqual([{ id: 1 }]))

    const failedRefresh = harness.table.refreshData()
    await nextTick()
    harness.pending[1]!.reject(new Error('server unavailable'))
    await failedRefresh

    expect(harness.table.data.value).toEqual([{ id: 1 }])
    expect(harness.table.error?.value).toBe('请求失败，请稍后重试')
    expect(harness.table.retry).toBeTypeOf('function')

    const retryRequest = harness.table.retry?.()
    await nextTick()
    expect(harness.table.error?.value).toBeNull()
    harness.pending[2]!.resolve({ list: [{ id: 2 }], total: 1, current: 1, size: 10, pages: 1 })
    await retryRequest

    expect(harness.table.data.value).toEqual([{ id: 2 }])
    expect(harness.table.error?.value).toBeNull()
    harness.wrapper.unmount()
  })
})
