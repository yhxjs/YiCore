/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import ElementPlus from 'element-plus'
import { flushPromises, mount } from '@vue/test-utils'
import { computed, onMounted, ref } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import type {
  YcMetricsChainTopVO,
  YcMetricsNodeTopVO,
  YcMetricsOverviewVO,
  YcMetricsQueryDTO,
  YcMetricsTrendPointVO
} from '@/api/engine/metrics'
import MetricsView from '@/views/engine/metrics/index.vue'

const metricsApi = vi.hoisted(() => ({
  fetchMetricsOverview: vi.fn(),
  fetchMetricsTrend: vi.fn(),
  fetchMetricsChainTop: vi.fn(),
  fetchMetricsNodeTop: vi.fn(),
  fetchMetricsDecisionRules: vi.fn().mockResolvedValue([])
}))

vi.mock('@/api/engine/metrics', () => metricsApi)

interface Deferred<T> {
  promise: Promise<T>
  resolve: (value: T) => void
  reject: (reason: Error) => void
}

interface MetricsBatch {
  overview: Deferred<YcMetricsOverviewVO>
  trend: Deferred<YcMetricsTrendPointVO[]>
  chainTop: Deferred<YcMetricsChainTopVO[]>
  nodeTop: Deferred<YcMetricsNodeTopVO[]>
}

interface MetricsViewModel {
  loading: boolean
  nodeTopLoading: boolean
  overview: YcMetricsOverviewVO | null
  nodeTopList: YcMetricsNodeTopVO[]
  searchForm: { preset: string; startTime: string; endTime: string; chainName?: string; orderBy: 'fail' | 'avgDuration' }
  loadAll: () => Promise<void>
  loadNodeTop: () => Promise<void>
  onPresetChange: (preset: string) => void
  onCustomChange: (range: [string, string] | null) => void
}

const deferred = <T>(): Deferred<T> => {
  let resolve = (_value: T): void => {}
  let reject = (_reason: Error): void => {}
  const promise = new Promise<T>((done, fail) => {
    resolve = done
    reject = fail
  })
  return { promise, resolve, reject }
}

const overview = (marker: number): YcMetricsOverviewVO => ({
  totalCount: marker,
  successCount: marker,
  failCount: 0,
  runningCount: 0,
  successRate: 100,
  avgDurationMs: marker,
  p50DurationMs: marker,
  p95DurationMs: marker,
  p99DurationMs: marker,
  sampleSize: marker
})

const trend = (marker: number): YcMetricsTrendPointVO[] => [{
  bucketStart: `bucket-${marker}`,
  totalCount: marker,
  successCount: marker,
  failCount: 0,
  successRate: 100,
  avgDurationMs: marker
}]

const chainTop = (marker: number): YcMetricsChainTopVO[] => [{
  chainName: `chain-${marker}`,
  totalCount: marker,
  successCount: marker,
  failCount: 0,
  successRate: 100,
  avgDurationMs: marker,
  p95DurationMs: marker,
  percentileApproximate: false
}]

const nodeTop = (marker: number): YcMetricsNodeTopVO[] => [{
  chainCode: `owner-${marker}`,
  nodeId: `node-${marker}`,
  nodeName: `Node ${marker}`,
  nodeType: 'COMPONENT',
  failCount: marker,
  totalCount: marker,
  failRate: 100,
  avgDurationMs: marker,
  p95DurationMs: marker,
  percentileApproximate: false
}]

const queueBatch = (): MetricsBatch => {
  const batch = {
    overview: deferred<YcMetricsOverviewVO>(),
    trend: deferred<YcMetricsTrendPointVO[]>(),
    chainTop: deferred<YcMetricsChainTopVO[]>(),
    nodeTop: deferred<YcMetricsNodeTopVO[]>()
  }
  metricsApi.fetchMetricsOverview.mockReturnValueOnce(batch.overview.promise)
  metricsApi.fetchMetricsTrend.mockReturnValueOnce(batch.trend.promise)
  metricsApi.fetchMetricsChainTop.mockReturnValueOnce(batch.chainTop.promise)
  metricsApi.fetchMetricsNodeTop.mockReturnValueOnce(batch.nodeTop.promise)
  return batch
}

const resolveBatch = (batch: MetricsBatch, marker: number): void => {
  batch.overview.resolve(overview(marker))
  batch.trend.resolve(trend(marker))
  batch.chainTop.resolve(chainTop(marker))
  batch.nodeTop.resolve(nodeTop(marker))
}

const mountView = () => mount(MetricsView, {
  global: {
    plugins: [ElementPlus],
    stubs: { ArtLineChart: { name: 'ArtLineChart', props: ['data'], template: '<div />' } }
  }
})

describe('metrics request ownership', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.stubGlobal('computed', computed)
    vi.stubGlobal('onMounted', onMounted)
    vi.stubGlobal('ref', ref)
  })

  afterEach(() => {
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  it('distinguishes nodes with the same ID by their owning chain', async () => {
    const batch = queueBatch()
    const wrapper = mountView()
    batch.overview.resolve(overview(2))
    batch.trend.resolve([])
    batch.chainTop.resolve([])
    batch.nodeTop.resolve([
      { ...nodeTop(1)[0]!, nodeId: 'shared-node', chainCode: 'owner-a' },
      { ...nodeTop(2)[0]!, nodeId: 'shared-node', chainCode: 'owner-b' }
    ])
    await flushPromises()

    const table = wrapper.get('[data-testid="metrics-node-hotspot"]')
    expect(table.text()).toContain('owner-a')
    expect(table.text()).toContain('owner-b')
    expect(table.findAll('tbody tr')).toHaveLength(2)
    wrapper.unmount()
  })

  it.each([
    ['2026-03-08T08:30:00Z', '1h', 1],
    ['2026-03-08T08:30:00Z', '24h', 24],
    ['2026-11-01T07:30:00Z', '1h', 1],
    ['2026-11-01T07:30:00Z', '24h', 24],
    ['2026-11-01T07:30:00Z', '7d', 7 * 24],
    ['2026-11-01T07:30:00Z', '30d', 30 * 24]
  ])('keeps %s %s preset at exactly %i elapsed hours across DST', async (instant, preset, hours) => {
    const previousTimeZone = process.env.TZ
    process.env.TZ = 'America/New_York'
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(new Date(instant))
    try {
      const initial = queueBatch()
      const wrapper = mountView()
      const view = wrapper.vm as unknown as MetricsViewModel
      resolveBatch(initial, 0)
      await flushPromises()

      const next = queueBatch()
      view.onPresetChange(preset)
      const query = metricsApi.fetchMetricsOverview.mock.lastCall?.[0] as {
        startTime: string
        endTime: string
      }
      expect(new Date(query.endTime).getTime() - new Date(query.startTime).getTime())
        .toBe(hours * 60 * 60 * 1000)
      expect(query.endTime).toBe(instant.replace('Z', '.000Z'))

      resolveBatch(next, 1)
      await flushPromises()
      wrapper.unmount()
    } finally {
      if (previousTimeZone === undefined) delete process.env.TZ
      else process.env.TZ = previousTimeZone
    }
  })

  it('moves the relative window forward when Query is clicked later', async () => {
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(new Date('2026-09-25T09:00:00Z'))
    const initial = queueBatch()
    const wrapper = mountView()
    const view = wrapper.vm as unknown as MetricsViewModel
    resolveBatch(initial, 0)
    await flushPromises()

    vi.setSystemTime(new Date('2026-09-25T11:00:00Z'))
    const next = queueBatch()
    const load = view.loadAll()
    const query = metricsApi.fetchMetricsOverview.mock.lastCall?.[0] as YcMetricsQueryDTO
    expect(query.startTime).toBe('2026-09-24T11:00:00.000Z')
    expect(query.endTime).toBe('2026-09-25T11:00:00.000Z')
    expect(metricsApi.fetchMetricsTrend.mock.lastCall?.[0]).toEqual(query)
    expect(metricsApi.fetchMetricsChainTop.mock.lastCall?.[0]).toEqual(query)
    expect(metricsApi.fetchMetricsNodeTop.mock.lastCall?.[0]).toEqual(query)

    resolveBatch(next, 1)
    await load
    wrapper.unmount()
  })

  it('does not send a previous window when a custom range is empty or cleared', async () => {
    const initial = queueBatch()
    const wrapper = mountView()
    const view = wrapper.vm as unknown as MetricsViewModel
    resolveBatch(initial, 0)
    await flushPromises()

    view.searchForm.preset = 'custom'
    view.onPresetChange('custom')
    await flushPromises()
    expect(wrapper.find('.metrics-filter__actions .el-button').attributes('disabled'))
      .toBeDefined()
    await view.loadAll()
    expect(metricsApi.fetchMetricsOverview).toHaveBeenCalledTimes(1)

    view.onCustomChange(['2026-09-25 09:00:00', '2026-09-25 09:00:00'])
    await view.loadAll()
    expect(metricsApi.fetchMetricsOverview).toHaveBeenCalledTimes(1)

    const selected = queueBatch()
    view.onCustomChange(['2026-09-25 08:00:00', '2026-09-25 09:00:00'])
    expect(metricsApi.fetchMetricsOverview).toHaveBeenCalledTimes(2)
    resolveBatch(selected, 1)
    await flushPromises()

    view.onCustomChange(null)
    await flushPromises()
    expect(view.searchForm.startTime).toBe('')
    expect(view.searchForm.endTime).toBe('')
    expect(wrapper.find('.metrics-filter__actions .el-button').attributes('disabled'))
      .toBeDefined()
    await view.loadAll()
    expect(metricsApi.fetchMetricsOverview).toHaveBeenCalledTimes(2)
    await view.loadNodeTop()
    expect(metricsApi.fetchMetricsNodeTop).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('explains execution modes and environments in Chinese while preserving their values', async () => {
    const batch = queueBatch()
    const wrapper = mountView()
    const options = wrapper.findAllComponents({ name: 'ElOption' })

    expect(options.map(option => option.props('label'))).toEqual([
      '调试执行（debug）',
      '业务执行（biz）',
      'Webhook 执行（webhook）',
      '开发',
      '测试',
      '生产'
    ])
    expect(options.map(option => option.props('value'))).toEqual([
      'debug', 'biz', 'webhook', 'development', 'test', 'production'
    ])

    resolveBatch(batch, 0)
    await flushPromises()
    wrapper.unmount()
  })

  it('marks only slow percentile values as approximate', async () => {
    const batch = queueBatch()
    const wrapper = mountView()

    batch.overview.resolve({
      ...overview(100),
      p50DurationMs: 10,
      p95DurationMs: 1000,
      p99DurationMs: 1005,
      percentileApproximate: true
    })
    batch.trend.resolve(trend(100))
    batch.chainTop.resolve(chainTop(100))
    batch.nodeTop.resolve(nodeTop(100))
    await flushPromises()

    const summary = wrapper.findAll('.metrics-summary__item')
    expect(summary[2]?.text()).toContain('P50')
    expect(summary[2]?.text()).not.toContain('≈')
    expect(summary[3]?.text()).toContain('P95')
    expect(summary[3]?.text()).not.toContain('≈')
    expect(summary[4]?.text()).toContain('≈ 1005 ms')
    wrapper.unmount()
  })

  it('preserves missing success rates and real zeroes in trend data', async () => {
    const batch = queueBatch()
    const wrapper = mountView()
    batch.overview.resolve(overview(3))
    batch.trend.resolve([100, null, 0, 100].map((successRate, index) => ({
      ...trend(index)[0]!,
      bucketStart: `bucket-${index}`,
      successRate
    })))
    batch.chainTop.resolve([])
    batch.nodeTop.resolve([])
    await flushPromises()

    const chart = wrapper.get('[data-testid="metrics-trend-rate"]').getComponent({ name: 'ArtLineChart' })
    expect(chart.props('data')).toEqual([{ name: '成功率 (%)', data: [100, null, 0, 100] }])
    wrapper.unmount()
  })

  it('does not let an older batch commit or clear the newer loading state', async () => {
    const older = queueBatch()
    const newer = queueBatch()
    const wrapper = mountView()
    const view = wrapper.vm as unknown as MetricsViewModel

    view.searchForm.chainName = 'newer'
    const newerLoad = view.loadAll()
    resolveBatch(older, 1)
    await flushPromises()

    expect(view.loading).toBe(true)
    expect(view.overview).toBeNull()

    resolveBatch(newer, 2)
    await newerLoad
    expect(view.overview?.totalCount).toBe(2)
    expect(view.loading).toBe(false)
    wrapper.unmount()
  })

  it('keeps the newer batch when an older batch responds last', async () => {
    const older = queueBatch()
    const newer = queueBatch()
    const wrapper = mountView()
    const view = wrapper.vm as unknown as MetricsViewModel

    view.searchForm.chainName = 'newer'
    const newerLoad = view.loadAll()
    resolveBatch(newer, 2)
    await newerLoad
    resolveBatch(older, 1)
    await flushPromises()

    expect(view.overview?.totalCount).toBe(2)
    expect(view.nodeTopList[0]?.nodeId).toBe('node-2')
    wrapper.unmount()
  })

  it('gives node ranking refreshes an independent latest-request owner', async () => {
    const initial = queueBatch()
    const wrapper = mountView()
    const view = wrapper.vm as unknown as MetricsViewModel
    resolveBatch(initial, 0)
    await flushPromises()

    const older = deferred<YcMetricsNodeTopVO[]>()
    const newer = deferred<YcMetricsNodeTopVO[]>()
    metricsApi.fetchMetricsNodeTop
      .mockReturnValueOnce(older.promise)
      .mockReturnValueOnce(newer.promise)

    view.searchForm.orderBy = 'fail'
    const olderLoad = view.loadNodeTop()
    view.searchForm.orderBy = 'avgDuration'
    const newerLoad = view.loadNodeTop()

    const olderSignal = metricsApi.fetchMetricsNodeTop.mock.calls.at(-2)?.[1] as AbortSignal
    expect(olderSignal.aborted).toBe(true)
    older.resolve(nodeTop(1))
    await olderLoad
    expect(view.nodeTopLoading).toBe(true)
    expect(view.nodeTopList).toEqual([])

    newer.resolve(nodeTop(2))
    await newerLoad
    expect(view.nodeTopLoading).toBe(false)
    expect(view.nodeTopList[0]?.nodeId).toBe('node-2')
    wrapper.unmount()
  })

  it('keeps the applied filters when only the node ranking order changes', async () => {
    const initial = queueBatch()
    const wrapper = mountView()
    const view = wrapper.vm as unknown as MetricsViewModel
    resolveBatch(initial, 0)
    await flushPromises()

    const applied = queueBatch()
    view.searchForm.chainName = 'chain-a'
    const appliedLoad = view.loadAll()
    resolveBatch(applied, 1)
    await appliedLoad

    metricsApi.fetchMetricsNodeTop.mockResolvedValueOnce(nodeTop(2))
    view.searchForm.chainName = 'chain-b'
    view.searchForm.orderBy = 'avgDuration'
    await view.loadNodeTop()

    const nodeQuery = metricsApi.fetchMetricsNodeTop.mock.lastCall?.[0] as {
      chainName?: string
      orderBy?: string
    }
    expect(nodeQuery.chainName).toBe('chain-a')
    expect(nodeQuery.orderBy).toBe('avgDuration')
    wrapper.unmount()
  })

  it('sends local filter times as absolute ISO instants', async () => {
    const initial = queueBatch()
    const wrapper = mountView()
    const view = wrapper.vm as unknown as MetricsViewModel
    resolveBatch(initial, 0)
    await flushPromises()

    const next = queueBatch()
    view.searchForm.preset = 'custom'
    view.onCustomChange(['2026-09-25 08:00:00', '2026-09-25 09:00:00'])

    const query = metricsApi.fetchMetricsOverview.mock.lastCall?.[0] as {
      startTime: string
      endTime: string
    }
    expect(query.startTime).toBe(new Date(2026, 8, 25, 8).toISOString())
    expect(query.endTime).toBe(new Date(2026, 8, 25, 9).toISOString())

    resolveBatch(next, 1)
    await flushPromises()
    wrapper.unmount()
  })

  it('keeps a chosen custom window fixed when Query is clicked later', async () => {
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(new Date('2026-09-25T09:00:00Z'))
    const initial = queueBatch()
    const wrapper = mountView()
    const view = wrapper.vm as unknown as MetricsViewModel
    resolveBatch(initial, 0)
    await flushPromises()

    const selected = queueBatch()
    view.searchForm.preset = 'custom'
    view.onPresetChange('custom')
    view.onCustomChange(['2026-09-25 08:00:00', '2026-09-25 09:00:00'])
    const selectedQuery = metricsApi.fetchMetricsOverview.mock.lastCall?.[0] as YcMetricsQueryDTO
    resolveBatch(selected, 1)
    await flushPromises()

    vi.setSystemTime(new Date('2026-09-25T11:00:00Z'))
    const refreshed = queueBatch()
    const load = view.loadAll()
    expect(metricsApi.fetchMetricsOverview.mock.lastCall?.[0]).toEqual(selectedQuery)
    resolveBatch(refreshed, 2)
    await load
    wrapper.unmount()
  })

  it('clears the previous summary and shows a persistent error when the new summary fails', async () => {
    const first = queueBatch()
    const wrapper = mountView()
    const view = wrapper.vm as unknown as MetricsViewModel
    resolveBatch(first, 1)
    await flushPromises()

    const second = queueBatch()
    view.searchForm.chainName = 'new-chain'
    const load = view.loadAll()
    expect(view.overview).toBeNull()
    expect(view.nodeTopList).toEqual([])

    second.overview.reject(new Error('请求失败'))
    second.trend.resolve(trend(2))
    second.chainTop.resolve(chainTop(2))
    second.nodeTop.resolve(nodeTop(2))
    await load
    await flushPromises()

    expect(view.overview).toBeNull()
    expect(view.nodeTopList[0]?.nodeId).toBe('node-2')
    expect(wrapper.find('[data-testid="metrics-summary-error"]').text())
      .toContain('指标摘要加载失败')
    wrapper.unmount()
  })

  it('keeps the new summary while showing a persistent node ranking error', async () => {
    const first = queueBatch()
    const wrapper = mountView()
    const view = wrapper.vm as unknown as MetricsViewModel
    resolveBatch(first, 1)
    await flushPromises()

    const second = queueBatch()
    view.searchForm.chainName = 'new-chain'
    const load = view.loadAll()
    second.overview.resolve(overview(2))
    second.trend.resolve(trend(2))
    second.chainTop.resolve(chainTop(2))
    second.nodeTop.reject(new Error('请求失败'))
    await load
    await flushPromises()

    expect(view.overview?.totalCount).toBe(2)
    expect(view.nodeTopList).toEqual([])
    expect(wrapper.find('[data-testid="metrics-node-error"]').text())
      .toContain('节点排行加载失败')
    wrapper.unmount()
  })
})
