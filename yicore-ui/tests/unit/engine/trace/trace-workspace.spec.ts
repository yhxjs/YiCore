/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { mount } from '@vue/test-utils'
import TraceInbox from '@/views/engine/trace/modules/trace-inbox.vue'
import TraceTriageBar from '@/views/engine/trace/modules/trace-triage-bar.vue'
import TraceDetailPanel from '@/views/engine/trace/modules/trace-detail-panel.vue'
import { describe, expect, it } from 'vitest'

import type { YcExecLogVO, YcExecStepVO, YcTraceDetailVO } from '@/api/engine/trace'
import {
  absoluteTracePresetRange,
  attentionTypeForSegment,
  formatTraceStatus,
  recentHourRange,
  summarizeTraceEvents,
  toAbsoluteTraceTime,
  todayRange
} from '@/views/engine/trace/modules/trace-workspace'

const event = (
  eventType: YcExecStepVO['eventType'],
  stepOrder: number,
  overrides: Partial<YcExecStepVO> = {}
): YcExecStepVO => ({
  traceId: 'trace-1',
  stepOrder,
  eventType,
  attempt: 0,
  chainCode: 'orders',
  chainVersion: '7',
  detailJson: '{}',
  ...overrides
})

describe('Execution trace workspace helpers', () => {
  it('builds deterministic local recent-hour and today ranges', () => {
    const now = new Date(2026, 7, 7, 10, 30, 45)

    expect(recentHourRange(now)).toEqual({
      startTimeFrom: '2026-08-07 09:30:45',
      startTimeTo: '2026-08-07 10:30:45'
    })
    expect(todayRange(now)).toEqual({
      startTimeFrom: '2026-08-07 00:00:00',
      startTimeTo: '2026-08-07 10:30:45'
    })
  })

  it('converts a local trace filter into the same absolute instant across time zones', () => {
    const previousTimeZone = process.env.TZ
    try {
      process.env.TZ = 'Asia/Shanghai'
      expect(toAbsoluteTraceTime('2026-09-25 08:00:00'))
        .toBe('2026-09-25T00:00:00.000Z')
      const today = todayRange(new Date('2026-09-25T01:00:00Z'))
      expect(toAbsoluteTraceTime(today.startTimeFrom))
        .toBe('2026-09-24T16:00:00.000Z')
      expect(toAbsoluteTraceTime(undefined)).toBeUndefined()
    } finally {
      if (previousTimeZone === undefined) delete process.env.TZ
      else process.env.TZ = previousTimeZone
    }
  })

  it('keeps the recent-hour preset at one elapsed hour during the repeated DST hour', () => {
    const previousTimeZone = process.env.TZ
    try {
      process.env.TZ = 'America/New_York'
      const now = new Date('2026-11-01T07:30:00Z')
      expect(absoluteTracePresetRange('lastHour', now)).toEqual({
        startTimeFrom: '2026-11-01T06:30:00.000Z',
        startTimeTo: '2026-11-01T07:30:00.000Z'
      })
      expect(absoluteTracePresetRange('today', now)).toEqual({
        startTimeFrom: '2026-11-01T04:00:00.000Z',
        startTimeTo: '2026-11-01T07:30:00.000Z'
      })
    } finally {
      if (previousTimeZone === undefined) delete process.env.TZ
      else process.env.TZ = previousTimeZone
    }
  })

  it('maps each triage segment to the server category contract', () => {
    expect(attentionTypeForSegment('attention')).toBe('ATTENTION')
    expect(attentionTypeForSegment('all')).toBeUndefined()
    expect(attentionTypeForSegment('failed')).toBe('FAILED')
    expect(attentionTypeForSegment('slow')).toBe('SLOW')
    expect(attentionTypeForSegment('abnormal')).toBe('TRACE_ABNORMAL')
  })

  it('keeps trace status truthful when the outcome is not known', () => {
    expect(formatTraceStatus({ traceStatus: 'INCOMPLETE' })).toEqual({
      label: '轨迹不完整',
      tone: 'warning'
    })
    expect(formatTraceStatus({ traceStatus: 'UNKNOWN' })).toEqual({
      label: '状态未知',
      tone: 'info'
    })
    expect(formatTraceStatus({ traceStatus: 'RUNNING' })).toEqual({
      label: '执行中',
      tone: 'primary'
    })
    expect(formatTraceStatus({ traceStatus: 'COMPLETE', success: 0 })).toEqual({
      label: '执行失败',
      tone: 'danger'
    })
    expect(formatTraceStatus({ traceStatus: 'COMPLETE', success: 1 })).toEqual({
      label: '执行成功',
      tone: 'success'
    })
    expect(formatTraceStatus({} as YcExecLogVO)).toEqual({
      label: '结果未确定',
      tone: 'info'
    })
  })

  it('summarizes only real matching events and preserves sequence order', () => {
    const events = [
      event('CHAIN_FINISHED', 6),
      event('NODE_SUCCEEDED', 3),
      event('ATTEMPT_FINISHED', 4, { errorMsg: 'timeout' }),
      event('NODE_FAILED', 5),
      event('CHAIN_STARTED', 1),
      event('NODE_STARTED', 2)
    ]

    expect(summarizeTraceEvents(events).map(item => item.eventType)).toEqual([
      'CHAIN_STARTED',
      'ATTEMPT_FINISHED',
      'NODE_FAILED',
      'CHAIN_FINISHED'
    ])
    expect(events.map(item => item.stepOrder)).toEqual([6, 3, 4, 5, 1, 2])
  })
})

describe('TraceInbox', () => {
  const baseRows: YcExecLogVO[] = [
    { id: '1', traceId: 't-1', chainName: 'chain-a', success: 1, startTime: '2026-01-01 00:00:00', durationMs: 42 },
    { id: '2', traceId: 't-2', chainName: 'chain-b', success: 0, startTime: '2026-01-01 00:01:00', durationMs: 120 },
    { id: '3', traceId: 't-3', chainName: 'chain-c', success: null, startTime: '2026-01-01 00:02:00', durationMs: null }
  ]

  const baseProps: InstanceType<typeof TraceInbox>['$props'] = {
    rows: baseRows,
    selectedTraceId: null,
    loading: false,
    error: null,
    currentPage: 1,
    pageSize: 20,
    total: 3,
    emptyMessage: '暂无轨迹',
    slowThresholdMs: 1000
  }

  it('renders one row per trace', () => {
    const wrapper = mount(TraceInbox, { props: baseProps })
    expect(wrapper.findAll('[data-testid="trace-row"]')).toHaveLength(3)
  })

  it('emits select with the clicked trace', async () => {
    const wrapper = mount(TraceInbox, { props: baseProps })
    await wrapper.get('[data-trace-id="t-2"]').trigger('click')
    expect(wrapper.emitted('select')).toEqual([[baseRows[1]]])
  })

  it('shows loading skeleton when loading', () => {
    const wrapper = mount(TraceInbox, { props: { ...baseProps, loading: true } })
    expect(wrapper.find('.inbox-skeleton').exists()).toBe(true)
    expect(wrapper.findAll('[data-testid="trace-row"]')).toHaveLength(0)
  })

  it('shows error state and emits retry', async () => {
    const wrapper = mount(TraceInbox, { props: { ...baseProps, error: '网络异常' } })
    expect(wrapper.text()).toContain('轨迹列表加载失败')
    await wrapper.get('.inbox-state button').trigger('click')
    expect(wrapper.emitted('retry')).toBeTruthy()
  })
})

describe('TraceTriageBar', () => {
  const baseProps: InstanceType<typeof TraceTriageBar>['$props'] = {
    activeSegment: 'all',
    summary: {
      totalCount: 10,
      attentionCount: 4,
      failedCount: 2,
      slowCount: 1,
      abnormalCount: 1,
      slowThresholdMs: 1000
    },
    summaryError: null,
    timePreset: 'today',
    summaryLoading: false,
    refreshing: false,
    searchExpanded: false
  }

  it('renders preset label', () => {
    const wrapper = mount(TraceTriageBar, { props: baseProps })
    expect(wrapper.get('.scope-label').text()).toBe('今天')
  })

  it('renders segment buttons with counts', () => {
    const wrapper = mount(TraceTriageBar, { props: baseProps })
    const buttons = wrapper.findAll('.segment-button')
    expect(buttons.map(button => button.get('.segment-label').text()))
      .toEqual(['需关注', '全部', '失败', '慢调用', '轨迹异常'])
    expect(buttons.map(button => button.get('.segment-count').text()))
      .toEqual(['4', '10', '2', '1', '1'])
  })

  it('emits the selected segment through the current component contract', async () => {
    const wrapper = mount(TraceTriageBar, { props: baseProps })
    await wrapper.get('.segment-button:nth-child(3)').trigger('click')
    expect(wrapper.emitted('update:activeSegment')).toEqual([['failed']])
  })
})

describe('TraceDetailPanel', () => {
  const detail: YcTraceDetailVO = {
    chainName: 'my-chain',
    chainCode: 'chain-a',
    chainVersion: '1',
    compiledHash: 'hash-a',
    traceId: 't-1',
    traceStatus: 'COMPLETE',
    lastEventSequence: 0,
    steps: [],
    graphs: [],
    stepTotal: 0,
    hasMore: false,
    success: 1,
    startTime: '2026-01-01',
    durationMs: 42
  }

  it('renders detail when provided', () => {
    const wrapper = mount(TraceDetailPanel, {
      props: {
        detail,
        loading: false,
        error: null,
        showClose: false
      }
    })
    expect(wrapper.text()).toContain('my-chain')
    expect(wrapper.text()).toContain('t-1')
  })

  it('shows loading skeleton when loading', () => {
    const wrapper = mount(TraceDetailPanel, {
      props: { detail: null, loading: true, error: null, showClose: false }
    })
    expect(wrapper.find('.detail-loading').exists()).toBe(true)
  })

  it('shows error and emits retry', async () => {
    const wrapper = mount(TraceDetailPanel, {
      props: { detail: null, loading: false, error: '超时', showClose: false }
    })
    expect(wrapper.text()).toContain('轨迹详情加载失败')
    await wrapper.get('.detail-state button').trigger('click')
    expect(wrapper.emitted('retry')).toBeTruthy()
  })
})
