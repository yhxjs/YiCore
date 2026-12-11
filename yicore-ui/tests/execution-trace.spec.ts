import { mockAdministratorSession } from './helpers/auth-session'
/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { expect, test, type Page } from '@playwright/test'

import type { YcTraceDetailVO } from '../src/api/engine/trace'
import { visualTraceFixture } from './helpers/trace-visual-fixture'

const eventTypes = [
  'CHAIN_STARTED',
  'CHAIN_FINISHED',
  'NODE_STARTED',
  'NODE_SUCCEEDED',
  'NODE_FAILED',
  'ATTEMPT_STARTED',
  'ATTEMPT_FINISHED',
  'BRANCH_STARTED',
  'BRANCH_FINISHED',
  'LOOP_ITERATION_STARTED',
  'LOOP_ITERATION_FINISHED',
  'SCRIPT_PROCESS_STARTED',
  'SCRIPT_PROCESS_FINISHED',
  'CONTEXT_PATCH_APPLIED'
] as const

type TraceKind = 'complete' | 'failed' | 'slow' | 'incomplete' | 'unknown'

const traceNames: Record<TraceKind, string> = {
  complete: '订单发布',
  failed: '订单校验',
  slow: '结算聚合',
  incomplete: '库存同步',
  unknown: '风控检查'
}

const api = (data: unknown) => ({ code: 200, msg: 'ok', data })

const traceDetail = (kind: TraceKind, traceId = `trace-execution-${kind}`): YcTraceDetailVO => {
  const terminal = kind === 'complete' || kind === 'failed' || kind === 'slow'
  const success = kind === 'failed' ? 0 : terminal ? 1 : null
  const traceStatus = kind === 'incomplete'
    ? 'INCOMPLETE'
    : kind === 'unknown' ? 'UNKNOWN' : 'COMPLETE'
  const durationMs = kind === 'slow' ? 820 : terminal ? 18 : null
  const execId = ({ complete: '41', failed: '42', slow: '43', incomplete: '44', unknown: '45' })[kind]

  return {
    id: execId,
    traceId,
    chainName: traceNames[kind],
    chainCode: kind,
    chainVersion: '7',
    compiledHash: `sha256:${kind}-v7`,
    traceStatus,
    lastEventSequence: terminal ? 14 : 0,
    executeMode: 'debug',
    graphs: [],
    stepTotal: terminal ? eventTypes.length : 0,
    hasMore: false,
    requestId: null,
    operatorId: null,
    operatorName: 'alice',
    requestJson: '{"orderId":"A-100"}',
    responseJson: success === 1 ? '{"accepted":true}' : null,
    success,
    errorMsg: kind === 'failed' ? '订单金额校验失败' : null,
    durationMs,
    startTime: '2026-08-07 10:00:00',
    endTime: terminal ? '2026-08-07 10:00:01' : null,
    createTime: '2026-08-07 10:00:00',
    errorStack: kind === 'failed' ? 'ValidationException: amount mismatch' : null,
    steps: terminal
      ? [...eventTypes].reverse().map((eventType, index) => {
          const stepOrder = eventTypes.length - index
          const failedEvent = kind === 'failed' && eventType === 'NODE_FAILED'
          return {
            id: String(stepOrder),
            execId,
            traceId,
            stepOrder,
            nodeId: stepOrder <= 2 ? null : `node-${stepOrder}`,
            nodeName: stepOrder <= 2 ? null : `node-${stepOrder}`,
            nodeType: stepOrder <= 2 ? null : 'SCRIPT',
            eventType,
            attempt: eventType.startsWith('ATTEMPT_') ? 2 : 0,
            chainCode: kind,
            chainVersion: '7',
            detailJson: '{"fixture":true}',
            componentPath: eventType === 'LOOP_ITERATION_STARTED' ? ['demo_user_sms_polling v1'] : null,
            success: failedEvent ? 0 : null,
            errorMsg: failedEvent ? '订单金额校验失败' : null,
            startTime: '2026-08-07 10:00:00',
            endTime: '2026-08-07 10:00:00',
            durationMs: 1,
            contextSnapshot: null
          }
        })
      : []
  }
}

const listRow = (kind: TraceKind, traceId?: string) => {
  const { steps, errorStack, chainCode, ...row } = traceDetail(kind, traceId)
  void steps
  void errorStack
  void chainCode
  return row
}

async function mockPlatform(page: Page) {
  await page.route('**/api/auth/refresh', route => route.fulfill({ json: { code: 200, msg: 'ok', data: null } }))
  let debugTraceId: string | undefined
  await page.addInitScript(() => {
    document.cookie = 'yicore_token=e2e-token; Path=/'
    localStorage.setItem('yicore_username', 'alice')
  })
  await page.route('**/api/auth/me', route => route.fulfill({ json: { code: 200, msg: 'ok', data: mockAdministratorSession() } }))
  await page.route('**/api/auth/status', route => route.fulfill({
    json: api({ initialized: true, authenticated: true })
  }))
  await page.route('**/api/engine/flows**', route => route.fulfill({
    json: api({ list: [{ id: '1', code: 'orders', name: 'Orders', publishedVersion: 7 }], total: 1, current: 1, size: 20, pages: 1 })
  }))
  await page.route('**/api/engine/flows/1/published-contract', route => route.fulfill({
    json: api({ version: 7, inputSchema: { type: 'object', properties: {} }, outputSchema: { type: 'object', properties: {} } })
  }))
  await page.route('**/api/engine/execute/debug', route => {
    const request: { traceId: string } = route.request().postDataJSON()
    debugTraceId = request.traceId
    return route.fulfill({ json: api({
      traceId: debugTraceId,
      chainCode: 'orders',
      chainVersion: '7',
      compiledHash: 'sha256:complete-v7',
      traceStatus: 'COMPLETE',
      lastEventSequence: 14,
      executionStatus: 'SUCCEEDED',
      success: true,
      durationMs: 18,
      message: '执行成功',
      data: { accepted: true },
      steps: []
    }) })
  })
  await page.route('**/api/engine/trace/summary**', route => route.fulfill({
    json: api({
      totalCount: 5,
      attentionCount: 4,
      failedCount: 1,
      slowCount: 1,
      abnormalCount: 2,
      slowThresholdMs: 500
    })
  }))
  await page.route('**/api/engine/trace/list**', route => {
    const url = new URL(route.request().url())
    const exactTraceId = url.searchParams.get('traceId')
    let kinds: TraceKind[]
    if (exactTraceId) {
      const kind = exactTraceId === debugTraceId
        ? 'complete' : exactTraceId.replace('trace-execution-', '') as TraceKind
      kinds = kind in traceNames ? [kind] : []
    } else {
      const attentionType = url.searchParams.get('attentionType')
      kinds = attentionType === 'FAILED'
        ? ['failed']
        : attentionType === 'SLOW'
          ? ['slow']
          : attentionType === 'TRACE_ABNORMAL'
            ? ['incomplete', 'unknown']
            : attentionType === 'ATTENTION'
              ? ['failed', 'incomplete', 'unknown', 'slow']
              : ['failed', 'incomplete', 'unknown', 'slow', 'complete']
    }
    return route.fulfill({
      json: api({
        list: kinds.map(kind => listRow(kind, exactTraceId === debugTraceId ? debugTraceId : undefined)),
        total: kinds.length,
        current: Number(url.searchParams.get('current') || 1),
        size: Number(url.searchParams.get('size') || 20), pages: Math.ceil((kinds.length) / (Number(url.searchParams.get('size') || 20)))
      })
    })
  })
  await page.route(/\/api\/engine\/trace\/trace-execution-(complete|failed|slow|incomplete|unknown)$/, async route => {
    const kind = route.request().url().match(/trace-execution-([a-z]+)$/)?.[1] as TraceKind
    if (kind === 'failed') {
      await new Promise(resolve => setTimeout(resolve, 220))
    }
    if (kind === 'slow') {
      await new Promise(resolve => setTimeout(resolve, 20))
    }
    return route.fulfill({ json: api(traceDetail(kind)) })
  })
  await page.route(/\/api\/engine\/trace\/[a-f0-9]{32}$/, route => {
    const requestedTraceId = new URL(route.request().url()).pathname.split('/').at(-1)
    if (requestedTraceId !== debugTraceId) return route.fallback()
    return route.fulfill({ json: api(traceDetail('complete', debugTraceId)) })
  })
}

const waitForCategoryRequest = (page: Page, attentionType?: string) =>
  page.waitForRequest(request => {
    if (!request.url().includes('/api/engine/trace/list')) return false
    const value = new URL(request.url()).searchParams.get('attentionType')
    return attentionType ? value === attentionType : value == null
  })

async function assertNoHorizontalOverflow(page: Page) {
  await expect.poll(() => page.evaluate(() =>
    document.documentElement.scrollWidth <= window.innerWidth
  )).toBe(true)
}

test.describe('Execution trace triage workspace', () => {
  test('changes the page size using its named keyboard control', async ({ page }, info) => {
    test.skip(info.project.name !== 'chromium', 'Page size control is desktop only')
    await mockPlatform(page)
    await page.goto('/engine/trace')
    const pageSize = page.getByRole('combobox', { name: '每页轨迹条数', exact: true })
    await expect(pageSize).toBeVisible()
    await pageSize.press('ArrowDown')
    const request = page.waitForRequest(request => {
      const url = new URL(request.url())
      return url.pathname === '/api/engine/trace/list'
        && url.searchParams.get('size') === '50' && url.searchParams.get('current') === '1'
    })
    await page.getByRole('option', { name: '50 条/页', exact: true }).click()
    await request
    await expect(page.locator('.el-select').filter({ has: pageSize })).toContainText('50 条/页')
  })

  test('opens public trace details without internal permissions or fabricated metadata', async ({ page }) => {
    await mockPlatform(page)
    const reader = { ...mockAdministratorSession(), superAdmin: false, roleIds: ['viewer'], permissions: ['trace:read'] }
    const publicDetail = { ...traceDetail('complete'), compiledHash: null, lastEventSequence: null, steps: [], stepTotal: 0 }
    await page.route('**/api/auth/me', route => route.fulfill({ json: api(reader) }))
    await page.route('**/api/engine/trace/list**', route => route.fulfill({
      json: api({ list: [publicDetail], total: 1, current: 1, size: 20, pages: 1 })
    }))
    await page.route('**/api/engine/trace/trace-execution-complete', route => route.fulfill({ json: api(publicDetail) }))
    await page.goto('/engine/trace?traceId=trace-execution-complete')
    const panel = page.getByTestId('trace-detail-panel')
    await expect(panel.getByTestId('trace-chain-version')).toContainText('7')
    await expect(panel.getByTestId('trace-compiled-hash')).toHaveCount(0)
    await expect(panel.getByText('最后事件序列', { exact: true })).toHaveCount(0)
    await expect(panel.getByRole('alert')).toHaveCount(0)
    await expect(panel).toContainText('trace-execution-complete')
  })

  test('visualizes all event pages and drills into a component and individual loop iterations', async ({ page }) => {
    await mockPlatform(page)
    const detail = visualTraceFixture()
    let remainingPages = 0
    await page.route('**/api/engine/trace/trace-execution-complete**', route => {
      const cursor = Number(new URL(route.request().url()).searchParams.get('afterStepOrder') || 0)
      if (cursor) remainingPages++
      return route.fulfill({ json: api({ ...detail, steps: detail.steps.slice(cursor, cursor + 100),
        graphs: cursor ? detail.graphs : [detail.graphs![0]], hasMore: cursor + 100 < detail.steps.length }) })
    })
    await page.goto('/engine/trace?traceId=trace-execution-complete')
    const visual = page.getByTestId('trace-visualization')
    await expect(visual.getByRole('searchbox').or(visual.getByRole('textbox', { name: '搜索当前画布' }))).toBeVisible()
    await expect.poll(() => remainingPages).toBe(1)
    await expect(visual.locator('[data-node-id="M_123456"]')).toHaveAttribute('data-execution-state', '未执行')
    await expect(visual.locator('[data-node-id="E_123456"]')).toHaveAttribute('data-execution-state', '成功 · 12 ms')
    const search = visual.getByRole('textbox', { name: '搜索当前画布' })
    await search.fill('C_123456')
    await visual.locator('.canvas-search-results').getByRole('button', { name: /短信通知/ }).click()
    await expect(visual.getByTestId('trace-visual-node-detail')).toContainText('短信通知')
    await expect(visual.getByTestId('trace-node-input')).toContainText('13800138000')
    await expect(visual.getByTestId('trace-node-output')).toContainText('demo-message')
    await visual.getByRole('button', { name: '查看组件', exact: true }).click()
    await expect(visual.getByRole('navigation', { name: '执行轨迹层级' })).toContainText('短信通知')
    await search.fill('F_123456')
    await visual.locator('.canvas-search-results').getByRole('button', { name: /轮询回执/ }).click()
    await visual.getByRole('button', { name: '查看循环体', exact: true }).click()
    await expect(visual.getByRole('combobox', { name: '选择执行轮次或调用' })).toBeVisible()
    await expect(visual.locator('[data-node-id="A_123456"]')).toHaveAttribute('data-execution-state', '成功 · 12 ms')
    await visual.locator('.iteration-select .el-select__wrapper').click()
    await page.getByRole('option', { name: '第 2 轮', exact: true }).click()
    await search.fill('查询短信状态')
    await visual.locator('.canvas-search-results').getByRole('button', { name: /查询短信状态/ }).click()
    await expect(visual.getByTestId('trace-node-input')).toContainText('demo-message')
    await expect(visual.getByTestId('trace-node-output')).toContainText('"attempt": 2')
    await visual.getByText('查看节点事件（5 条）').click()
    const secondStart = detail.steps.find(step => step.eventType === 'LOOP_ITERATION_STARTED' && JSON.parse(step.detailJson).number === 2)!.stepOrder
    const selectedEvent = detail.steps.find(step => step.stepOrder > secondStart && step.nodeId === 'A_123456')!
    await expect(visual.getByTestId('trace-visual-node-detail')).toContainText(`#${selectedEvent.stepOrder}`)
    await visual.getByRole('navigation', { name: '执行轨迹层级' }).getByRole('button', { name: /流程画布/ }).click()
    await expect(visual.locator('[data-node-id="S_123456"]')).toBeVisible()
    await assertNoHorizontalOverflow(page)
  })

  test('does not present a partial graph as complete when an event page fails', async ({ page }) => {
    await mockPlatform(page)
    const detail = visualTraceFixture()
    await page.route('**/api/engine/trace/trace-execution-complete**', route => {
      const cursor = Number(new URL(route.request().url()).searchParams.get('afterStepOrder') || 0)
      return cursor ? route.fulfill({ status: 503, json: { code: 503, msg: '暂时不可用' } })
        : route.fulfill({ json: api({ ...detail, steps: detail.steps.slice(0, 100), hasMore: true }) })
    })
    await page.goto('/engine/trace?traceId=trace-execution-complete')
    const visual = page.getByTestId('trace-visualization')
    await expect(visual.getByText('可视化轨迹加载失败')).toBeVisible()
    await expect(visual.locator('[data-node-id]')).toHaveCount(0)
    await expect(visual.getByRole('button', { name: '重新加载' })).toBeVisible()
  })

  test('keeps only one event page mounted while navigating by sequence', async ({ page }) => {
    await mockPlatform(page)
    await page.route('**/api/engine/trace/trace-execution-complete**', route => {
      const cursor = Number(new URL(route.request().url()).searchParams.get('afterStepOrder') || 0)
      const base = traceDetail('complete')
      const steps = cursor === 100
        ? [{ ...base.steps[0], stepOrder: 101 }]
        : Array.from({ length: 100 }, (_, index) => ({
            ...base.steps[index % base.steps.length],
            stepOrder: index + 1
          }))
      return route.fulfill({ json: api({
        ...base,
        lastEventSequence: 101,
        stepTotal: 101,
        hasMore: cursor === 0,
        steps
      }) })
    })
    await page.goto('/engine/trace?traceId=trace-execution-complete')
    const panel = page.getByTestId('trace-detail-panel')
    await panel.getByRole('tab', { name: '事件' }).click()

    await expect(panel.getByTestId('trace-event')).toHaveCount(100)
    await panel.getByRole('button', { name: '下一页' }).click()
    await expect(panel.getByTestId('trace-event')).toHaveCount(1)
    await expect(panel.getByTestId('trace-event').first()).toContainText('#101')
    await expect(panel.getByRole('button', { name: '上一页' })).toBeFocused()
    await panel.getByRole('button', { name: '上一页' }).click()
    await expect(panel.getByTestId('trace-event')).toHaveCount(100)
    await expect(panel.getByRole('button', { name: '下一页' })).toBeFocused()
  })

  test('defaults to attention triage and sends server category filters', async ({ page }) => {
    await mockPlatform(page)
    const initialList = waitForCategoryRequest(page, 'ATTENTION')
    const initialSummary = page.waitForRequest(request =>
      request.url().includes('/api/engine/trace/summary')
    )

    await page.goto('/engine/trace')

    const listUrl = new URL((await initialList).url())
    await initialSummary
    expect(listUrl.searchParams.get('sortMode')).toBe('RISK')
    expect(listUrl.searchParams.get('startTimeFrom')).toBeTruthy()
    expect(listUrl.searchParams.get('startTimeTo')).toBeTruthy()
    await expect(page.getByRole('button', { name: /^需关注/ }))
      .toHaveAttribute('aria-pressed', 'true')
    await expect(page.getByText('>= 500ms')).toBeVisible()
    await expect(page.getByTestId('trace-inbox')).toBeVisible()
    await expect(page.getByTestId('trace-row')).toHaveCount(4)

    for (const [name, category, count] of [
      ['失败', 'FAILED', 1],
      ['慢调用', 'SLOW', 1],
      ['轨迹异常', 'TRACE_ABNORMAL', 2]
    ] as const) {
      const request = waitForCategoryRequest(page, category)
      await page.getByRole('button', { name: new RegExp(`^${name}`) }).click()
      expect(new URL((await request).url()).searchParams.get('sortMode')).toBe('RISK')
      await expect(page.getByTestId('trace-row')).toHaveCount(count)
    }

    const allRequest = waitForCategoryRequest(page)
    await page.getByRole('button', { name: /^全部/ }).click()
    expect(new URL((await allRequest).url()).searchParams.has('attentionType')).toBe(false)
    await expect(page.getByTestId('trace-row')).toHaveCount(5)
    await assertNoHorizontalOverflow(page)
  })

  test('refresh moves the relative trace window and keeps list and summary aligned', async ({ page }) => {
    await page.clock.setFixedTime(new Date('2026-09-25T09:00:00Z'))
    await mockPlatform(page)
    await page.goto('/engine/trace')
    await expect(page.getByTestId('trace-row')).toHaveCount(4)

    await page.clock.setFixedTime(new Date('2026-09-25T11:00:00Z'))
    const listRequest = page.waitForRequest(request => request.url().includes('/api/engine/trace/list'))
    const summaryRequest = page.waitForRequest(request => request.url().includes('/api/engine/trace/summary'))
    await page.getByRole('button', { name: '刷新当前数据' }).click()

    const listUrl = new URL((await listRequest).url())
    const summaryUrl = new URL((await summaryRequest).url())
    for (const url of [listUrl, summaryUrl]) {
      expect(url.searchParams.get('startTimeFrom')).toBe('2026-09-25T10:00:00.000Z')
      expect(url.searchParams.get('startTimeTo')).toBe('2026-09-25T11:00:00.000Z')
    }

    await page.getByRole('button', { name: '自定义', exact: true }).click()
    await page.clock.setFixedTime(new Date('2026-09-25T13:00:00Z'))
    const customListRequest = page.waitForRequest(request => request.url().includes('/api/engine/trace/list'))
    const customSummaryRequest = page.waitForRequest(request => request.url().includes('/api/engine/trace/summary'))
    await page.getByRole('button', { name: '刷新当前数据' }).click()
    for (const request of [await customListRequest, await customSummaryRequest]) {
      const url = new URL(request.url())
      expect(url.searchParams.get('startTimeFrom')).toBe('2026-09-25T10:00:00.000Z')
      expect(url.searchParams.get('startTimeTo')).toBe('2026-09-25T11:00:00.000Z')
    }
  })

  test('category and pagination queries advance the relative window for list and summary', async ({ page }, testInfo) => {
    test.skip(testInfo.project.name !== 'chromium')
    await page.clock.setFixedTime(new Date('2026-09-25T09:00:00Z'))
    await mockPlatform(page)
    await page.route('**/api/engine/trace/list**', route => {
      const url = new URL(route.request().url())
      return route.fulfill({ json: api({
        list: [listRow(url.searchParams.get('attentionType') === 'FAILED' ? 'failed' : 'complete')],
        total: 50,
        current: Number(url.searchParams.get('current') || 1),
        size: Number(url.searchParams.get('size') || 20), pages: Math.ceil((50) / (Number(url.searchParams.get('size') || 20)))
      }) })
    })
    await page.goto('/engine/trace')
    await expect(page.getByTestId('trace-row')).toHaveCount(1)

    const expectRangeAfter = async (action: () => Promise<void>, from: string, to: string) => {
      const listRequest = page.waitForRequest(
        request => request.url().includes('/api/engine/trace/list'), { timeout: 5_000 }
      )
      const summaryRequest = page.waitForRequest(
        request => request.url().includes('/api/engine/trace/summary'), { timeout: 5_000 }
      )
      await action()
      for (const request of [await listRequest, await summaryRequest]) {
        const url = new URL(request.url())
        expect(url.searchParams.get('startTimeFrom')).toBe(from)
        expect(url.searchParams.get('startTimeTo')).toBe(to)
      }
      return new URL((await listRequest).url())
    }

    await page.clock.setFixedTime(new Date('2026-09-25T11:00:00Z'))
    const categoryUrl = await expectRangeAfter(
      () => page.getByRole('button', { name: /^失败/ }).click(),
      '2026-09-25T10:00:00.000Z',
      '2026-09-25T11:00:00.000Z'
    )
    expect(categoryUrl.searchParams.get('attentionType')).toBe('FAILED')

    await page.clock.setFixedTime(new Date('2026-09-25T12:00:00Z'))
    const pageUrl = await expectRangeAfter(
      () => page.locator('.inbox-pagination .btn-next').click(),
      '2026-09-25T11:00:00.000Z',
      '2026-09-25T12:00:00.000Z'
    )
    expect(pageUrl.searchParams.get('current')).toBe('2')

    await page.clock.setFixedTime(new Date('2026-09-25T13:00:00Z'))
    const sizeUrl = await expectRangeAfter(async () => {
      await page.getByRole('combobox', { name: '每页轨迹条数', exact: true }).press('ArrowDown')
      await page.getByRole('option', { name: '10 条/页', exact: true }).click()
    }, '2026-09-25T12:00:00.000Z', '2026-09-25T13:00:00.000Z')
    expect(sizeUrl.searchParams.get('current')).toBe('1')
    expect(sizeUrl.searchParams.get('size')).toBe('10')

    await page.getByRole('button', { name: '自定义', exact: true }).click()
    await page.clock.setFixedTime(new Date('2026-09-25T15:00:00Z'))
    await expectRangeAfter(
      () => page.getByRole('button', { name: /^慢调用/ }).click(),
      '2026-09-25T12:00:00.000Z',
      '2026-09-25T13:00:00.000Z'
    )
  })

  test('debug deep link opens the responsive inspector with fourteen ordered events', async ({ page }) => {
    await mockPlatform(page)
    await page.goto('/engine/debug?chainName=orders')

    const executionRequest = page.waitForRequest(request => request.url().endsWith('/api/engine/execute/debug'))
    await page.getByRole('button', { name: '执行试跑' }).click()
    const request: { traceId: string } = (await executionRequest).postDataJSON()
    expect(request.traceId).toMatch(/^[a-f0-9]{32}$/)
    await expect(page.getByTestId('debug-chain-version')).toContainText('7')
    await expect(page.getByTestId('debug-compiled-hash')).toContainText('sha256:complete-v7')
    await expect(page.getByTestId('debug-trace-status')).toContainText('完整')

    await page.getByRole('button', { name: '查看轨迹' }).click()
    await expect(page).toHaveURL(new RegExp(`/engine/trace\\?traceId=${request.traceId}`))
    await expect(page.getByRole('button', { name: /^全部/ }))
      .toHaveAttribute('aria-pressed', 'true')
    await expect(page.getByTestId('trace-chain-version')).toContainText('7')
    await expect(page.getByTestId('trace-compiled-hash')).toContainText('sha256:complete-v7')
    await page.getByRole('tab', { name: '事件' }).click()
    await expect(page.getByTestId('trace-event')).toHaveCount(14)
    await expect(page.getByTestId('trace-event').first()).toContainText('#1')
    await expect(page.getByTestId('trace-event').first()).toContainText('CHAIN_STARTED')
    await expect(page.getByTestId('trace-event').filter({ hasText: 'LOOP_ITERATION_STARTED' })).toContainText('demo_user_sms_polling v1')

    const viewport = page.viewportSize()!
    if (viewport.width >= 1200) {
      await expect(page.getByTestId('trace-inline-inspector')).toBeVisible()
      await expect(page.locator('.el-drawer')).toHaveCount(0)
    } else {
      await expect(page.locator('.el-drawer')).toBeVisible()
      const drawer = await page.locator('.el-drawer').boundingBox()
      expect(drawer).not.toBeNull()
      expect(Math.round(drawer!.x + drawer!.width)).toBe(viewport.width)
    }
    await assertNoHorizontalOverflow(page)
  })

  test('rapid row changes keep the newest detail response', async ({ page }, testInfo) => {
    test.skip(testInfo.project.name !== 'chromium')
    await mockPlatform(page)
    await page.goto('/engine/trace')
    await expect(page.getByTestId('trace-row')).toHaveCount(4)

    await page.getByTestId('trace-row').nth(0).click()
    await page.getByTestId('trace-row').nth(3).click()

    await expect(page.getByRole('heading', { name: traceNames.slow })).toBeVisible()
    await expect(page.getByTestId('trace-detail-panel')).toContainText('trace-execution-slow')
    await page.waitForTimeout(260)
    await expect(page.getByRole('heading', { name: traceNames.slow })).toBeVisible()
  })

  test('INCOMPLETE and UNKNOWN remain explicit and never synthesize events', async ({ page }) => {
    await mockPlatform(page)

    for (const [kind, label] of [
      ['incomplete', '轨迹不完整'],
      ['unknown', '状态未知']
    ] as const) {
      await page.goto(`/engine/trace?traceId=trace-execution-${kind}`)
      await expect(page.getByTestId('trace-status')).toContainText(label)
      await page.getByRole('tab', { name: '事件' }).click()
      await expect(page.getByTestId('trace-event')).toHaveCount(0)
      await expect(page.getByTestId('trace-empty-events')).toBeVisible()
    }
    await assertNoHorizontalOverflow(page)
  })

  test('tablet and mobile drawers fit, expose touch targets and return focus', async ({ page }, testInfo) => {
    test.skip(testInfo.project.name !== 'chromium')
    await mockPlatform(page)

    for (const viewport of [
      { width: 1024, height: 768 },
      { width: 390, height: 844 },
      { width: 320, height: 700 }
    ]) {
      await page.setViewportSize(viewport)
      await page.goto('/engine/trace')
      const selectedRow = page.getByTestId('trace-row').first()
      await selectedRow.click()
      const drawerLocator = page.locator('.el-drawer')
      await expect(drawerLocator).toBeVisible()
      await expect(page.getByTestId('trace-inline-inspector')).toHaveCount(0)
      await expect.poll(async () => {
        const box = await drawerLocator.boundingBox()
        return box ? box.x + box.width : Number.POSITIVE_INFINITY
      }).toBeLessThanOrEqual(viewport.width)
      const drawer = await drawerLocator.boundingBox()
      expect(drawer).not.toBeNull()
      expect(drawer!.x).toBeGreaterThanOrEqual(0)
      expect(drawer!.x + drawer!.width).toBeLessThanOrEqual(viewport.width)

      if (viewport.width < 768) {
        for (const target of [
          page.getByRole('button', { name: /^需关注/ }),
          page.getByRole('button', { name: '关闭轨迹详情' }),
          page.getByRole('tab', { name: '概览' })
        ]) {
          const box = await target.boundingBox()
          expect(box).not.toBeNull()
          expect(box!.height).toBeGreaterThanOrEqual(44)
        }
      }

      if (viewport.width <= 390) {
        for (const segmentName of [
          /^需关注/,
          /^全部/,
          /^失败/,
          /^慢调用/,
          /^轨迹异常/
        ]) {
          const box = await page.getByRole('button', { name: segmentName }).boundingBox()
          expect(box).not.toBeNull()
          expect(box!.x).toBeGreaterThanOrEqual(0)
          expect(box!.x + box!.width).toBeLessThanOrEqual(viewport.width)
        }
      }

      await page.getByRole('button', { name: '关闭轨迹详情' }).click()
      await expect(page.locator('.el-drawer')).toBeHidden()
      await expect(selectedRow).toBeFocused()
      await assertNoHorizontalOverflow(page)
    }
  })
})
