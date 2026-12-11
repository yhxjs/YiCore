import { mockAdministratorSession } from './helpers/auth-session'
/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { expect, test, type Page } from '@playwright/test'

const api = (data: unknown) => ({ code: 200, msg: 'ok', data })

async function mockRuntimePlatform(page: Page) {
  await page.route('**/api/auth/refresh', route => route.fulfill({ json: api(null) }))
  await page.addInitScript(() => {
    document.cookie = 'yicore_token=runtime-token; Path=/'
    localStorage.setItem('yicore_username', 'alice')
  })
  await page.route('**/api/auth/me', route => route.fulfill({ json: { code: 200, msg: 'ok', data: mockAdministratorSession() } }))
  await page.route('**/api/auth/status', route => route.fulfill({ json: api({ initialized: true, authenticated: true }) }))
  await page.route('**/api/engine/metrics/overview**', route => route.fulfill({
    json: api({
      totalCount: 12840,
      successCount: 12516,
      failCount: 324,
      runningCount: 7,
      successRate: 97.5,
      avgDurationMs: 86,
      p50DurationMs: 51,
      p95DurationMs: 238,
      p99DurationMs: 417,
      sampleSize: 12840
    })
  }))
  await page.route('**/api/engine/metrics/trend**', route => route.fulfill({
    json: api([
      { bucketStart: '00:00', totalCount: 980, successRate: 97.4 },
      { bucketStart: '04:00', totalCount: 1320, successRate: 97.1 },
      { bucketStart: '08:00', totalCount: 2480, successRate: 97.5 },
      { bucketStart: '12:00', totalCount: 3150, successRate: 97.7 }
    ])
  }))
  await page.route('**/api/engine/metrics/chain-top**', route => route.fulfill({
    json: api([{
      chainName: 'order-risk-check',
      totalCount: 4520,
      successCount: 4431,
      failCount: 89,
      successRate: 98,
      avgDurationMs: 64,
      p95DurationMs: 142
    }])
  }))
  await page.route('**/api/engine/metrics/decision-rules**', route => route.fulfill({ json: api([]) }))
  await page.route('**/api/engine/metrics/node-top**', route => route.fulfill({
    json: api([{
      chainCode: 'order-risk-check',
      nodeId: 'risk-script',
      nodeName: '风险评分',
      nodeType: 'SCRIPT',
      failCount: 72,
      totalCount: 4520,
      failRate: 1.6,
      avgDurationMs: 42,
      p95DurationMs: 81
    }])
  }))
  await page.route('**/api/engine/flows**', route => route.fulfill({
    json: api({
      list: [{
        id: '1',
        code: 'order-risk-check',
        name: '订单风控链',
        publishedVersion: 7
      }],
      total: 1,
      current: 1,
      size: 200, pages: 1
    })
  }))
  await page.route('**/api/engine/flows/1/published-contract**', route => route.fulfill({
    json: api({ version: 7, inputSchema: { type: 'object', properties: {} }, outputSchema: { type: 'object', properties: {} } })
  }))
  await page.route('**/api/engine/execute/debug**', route => route.fulfill({
    json: api({
      success: true,
      executionStatus: 'SUCCEEDED',
      traceId: route.request().postDataJSON().traceId,
      chainCode: 'order-risk-check',
      chainVersion: '7',
      compiledHash: 'f91c8c342ae7',
      traceStatus: 'COMPLETE',
      lastEventSequence: 3,
      durationMs: 86,
      message: '执行成功',
      data: { riskLevel: 'LOW' },
      graphs: [], stepTotal: 1, hasMore: false,
      steps: [{
        traceId: route.request().postDataJSON().traceId,
        stepOrder: 1,
        eventType: 'NODE_SUCCEEDED',
        attempt: 0,
        chainCode: 'order-risk-check',
        chainVersion: '7',
        detailJson: '{}',
        nodeId: 'entry',
        nodeName: '入口',
        nodeType: 'START',
        success: 1,
        durationMs: 1,
        startTime: '2026-08-05 09:30:01'
      }]
    })
  }))
}

async function expectPageFits(page: Page) {
  await expect.poll(() => page.evaluate(() => ({
    documentFits: document.documentElement.scrollWidth <= window.innerWidth,
    bodyFits: document.body.scrollWidth <= window.innerWidth
  }))).toEqual({ documentFits: true, bodyFits: true })
}

async function expectMetricsTouchTargets(page: Page) {
  const heights = await page.locator([
    '.metrics-filter .el-radio-button__inner',
    '.metrics-filter .el-input__wrapper',
    '.metrics-filter .el-select__wrapper',
    '.metrics-filter .el-button'
  ].join(', ')).evaluateAll(elements => elements
    .filter(element => (element as HTMLElement).offsetParent !== null)
    .map(element => element.getBoundingClientRect().height))

  expect(heights.length).toBeGreaterThan(0)
  expect(Math.min(...heights)).toBeGreaterThanOrEqual(44)
}

test('metrics uses the dual chart and hotspot workspace', async ({ page }) => {
  await mockRuntimePlatform(page)
  await page.goto('/engine/metrics')

  await expect(page.getByText('调用量趋势', { exact: true })).toBeVisible()
  await expect(page.getByText('成功率趋势 (%)', { exact: true })).toBeVisible()
  await expect(page.locator('[data-testid="art-line-chart"]')).toHaveCount(2)
  await expect(page.getByText('12,840', { exact: true })).toBeVisible()
  await expect(page.getByText('97.5%', { exact: true })).toBeVisible()
  await expect(page.getByTestId('metrics-chain-hotspot').getByText('order-risk-check', { exact: true })).toBeVisible()
  await expect(page.getByTestId('metrics-node-hotspot').getByText('order-risk-check', { exact: true })).toBeVisible()
  await expectPageFits(page)
})

test('metrics preserves missing rates and exposes time-value tables', async ({ page }) => {
  await mockRuntimePlatform(page)
  await page.route('**/api/engine/metrics/trend**', route => route.fulfill({
    json: api([100, null, 0, 100].map((successRate, index) => ({
      bucketStart: `${index * 4}:00`,
      totalCount: successRate === null ? 0 : 10,
      successRate
    })))
  }))
  await page.goto('/engine/metrics')

  const chart = page.getByTestId('metrics-trend-rate')
  await expect(chart.locator('polyline')).toHaveCount(2)
  await expect(chart.locator('polygon')).toHaveCount(1)
  await expect(chart.locator('.art-line-chart__point')).toHaveCount(1)
  const table = chart.getByRole('table', { name: '趋势图：成功率 (%)' })
  await expect(table.getByRole('columnheader')).toHaveText(['时间', '成功率 (%)'])
  await expect(table.getByRole('rowheader')).toHaveText(['0:00', '4:00', '8:00', '12:00'])
  await expect(table.getByRole('cell')).toHaveText(['100', '无数据', '0', '100'])
  await expectPageFits(page)
})

test('debug keeps request and result in one responsive workspace', async ({ page }) => {
  await mockRuntimePlatform(page)
  await page.route('**/api/engine/flows/1/published-contract**', route => route.fulfill({
    json: api({ version: 7, inputSchema: { type: 'object', properties: {
      name: { type: 'string', default: 'Emily' }, count: { type: 'integer', default: 3 }, enabled: { type: 'boolean', default: true }
    }, required: ['name', 'count', 'enabled'] }, outputSchema: { type: 'object', properties: {} } })
  }))
  await page.goto('/engine/debug')

  await expect(page.getByTestId('debug-result-empty')).toHaveText('执行后显示结果')
  await page.setViewportSize({ width: 320, height: 700 })
  await page.locator('.debug-request-panel .el-select').click()
  await page.getByRole('option', { name: /order-risk-check/ }).click()
  await expect(page.getByRole('button', { name: '执行试跑', exact: true })).toBeEnabled()
  const json = page.getByRole('textbox', { name: '请求参数 JSON', exact: true })
  await expect(json).toHaveValue(JSON.stringify({ name: 'Emily', count: 3, enabled: true }, null, 2))
  await page.getByRole('textbox', { name: 'name', exact: true }).fill('Ada')
  await page.getByRole('spinbutton', { name: 'count', exact: true }).fill('5')
  await page.getByRole('spinbutton', { name: 'count', exact: true }).press('Tab')
  await expect(json).toHaveValue(JSON.stringify({ name: 'Ada', count: 5, enabled: true }, null, 2))
  await json.fill('{"name":"Emily","count":0,"enabled":false}')
  await page.getByRole('button', { name: '格式化', exact: true }).click()
  await expect(json).toHaveValue(JSON.stringify({ name: 'Emily', count: 0, enabled: false }, null, 2))
  await expect(page.getByRole('spinbutton', { name: 'count', exact: true })).toHaveValue('0')
  await expect(page.getByLabel('输入字段', { exact: true }).getByText('否（false）', { exact: true })).toBeVisible()
  const executionRequest = page.waitForRequest('**/api/engine/execute/debug')
  await page.getByRole('button', { name: '执行试跑' }).click()
  const submitted = (await executionRequest).postDataJSON()
  const traceId = submitted.traceId
  expect(submitted.params).toEqual({ name: 'Emily', count: 0, enabled: false })
  const headerBox = await page.locator('.app-header').boundingBox()
  const successMessage = page.locator('.el-message')
  await expect(successMessage).toBeVisible()
  expect(headerBox).not.toBeNull()
  await expect.poll(async () => (await successMessage.boundingBox())?.y ?? -1, { timeout: 1000 })
    .toBeGreaterThanOrEqual(headerBox!.y + headerBox!.height)
  await expect(page.getByText('执行结果', { exact: true })).toBeVisible()
  await expect(page.getByText(traceId, { exact: true })).toBeVisible()

  await page.setViewportSize({ width: 390, height: 844 })
  await expectPageFits(page)
  await page.setViewportSize({ width: 1440, height: 1000 })
  await expectPageFits(page)
})

for (const invalid of ['timeout', 'invalid envelope', 'empty data', 'null data', 'non-boolean success', 'missing traceId', 'wrong traceId']) {
test(`debug retains trace lookup after ${invalid} and requires an explicit retry choice`, async ({ page }) => {
  await mockRuntimePlatform(page)
  let traceId = ''
  let requests = 0
  await page.route('**/api/engine/execute/debug**', route => {
    requests += 1
    traceId = route.request().postDataJSON().traceId
    if (invalid === 'timeout') return route.fulfill({ status: 504, body: 'Gateway Timeout' })
    if (invalid === 'invalid envelope') return route.fulfill({ status: 200, body: '<html>Invalid API reply</html>' })
    const valid = { traceId, chainCode: 'order-risk-check', success: true, executionStatus: 'SUCCEEDED' }
    const data = invalid === 'empty data' ? {} : invalid === 'null data' ? null
      : invalid === 'non-boolean success' ? { ...valid, success: 'false' }
        : invalid === 'missing traceId' ? { ...valid, traceId: undefined }
          : { ...valid, traceId: 'different-execution' }
    return route.fulfill({ json: api(data) })
  })
  await page.goto('/engine/debug')
  await page.locator('.debug-request-panel .el-select').click()
  await page.getByRole('option', { name: /order-risk-check/ }).click()
  await expect(page.getByRole('button', { name: '执行试跑', exact: true })).toBeEnabled()
  await page.getByRole('button', { name: '执行试跑', exact: true }).click()
  await expect(page.getByTestId('debug-result-panel')).toContainText('结果未知')
  expect(traceId).toMatch(/^[0-9a-f]{32}$/)
  await expect(page.getByTestId('debug-result-panel')).toContainText(traceId)
  await page.getByRole('button', { name: '执行试跑', exact: true }).click()
  await expect(page.getByRole('dialog', { name: '确认重新执行' })).toBeVisible()
  await page.getByRole('button', { name: '返回查询', exact: true }).click()
  expect(requests).toBe(1)
  await expect(page.getByTestId('debug-result-panel')).toContainText(traceId)
  await page.route('**/api/engine/trace/**', route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/list')) return route.fulfill({ json: api({ list: [], total: 0, current: 1, size: 20, pages: 0 }) })
    if (path.endsWith('/summary')) return route.fulfill({ json: api({
      totalCount: 0, attentionCount: 0, failedCount: 0, slowCount: 0, abnormalCount: 0, slowThresholdMs: 1000
    }) })
    return route.fulfill({ json: { code: 404, msg: '执行记录暂未找到', data: null } })
  })
  await page.getByRole('button', { name: '查看轨迹', exact: true }).click()
  await expect(page).toHaveURL(new RegExp(`/engine/trace\\?traceId=${traceId}`))
})
}

test('runtime surfaces fit every supported viewport without browser problems', async ({ page }) => {
  const consoleProblems: string[] = []
  page.on('console', message => {
    if (message.type() === 'error' || message.type() === 'warning') {
      consoleProblems.push(message.text())
    }
  })
  page.on('pageerror', error => consoleProblems.push(error.message))
  await mockRuntimePlatform(page)

  for (const viewport of [
    { width: 1440, height: 900 },
    { width: 1024, height: 768 },
    { width: 390, height: 844 },
    { width: 320, height: 700 }
  ]) {
    await page.setViewportSize(viewport)
    await page.goto('/engine/metrics')
    await expect(page.locator('[data-testid="art-line-chart"]')).toHaveCount(2)
    await expectPageFits(page)
    if (viewport.width <= 767) {
      await expectMetricsTouchTargets(page)
    }

    await page.goto('/engine/debug')
    await expect(page.getByTestId('debug-result-empty')).toBeVisible()
    await expectPageFits(page)
  }

  expect(consoleProblems).toEqual([])
})
