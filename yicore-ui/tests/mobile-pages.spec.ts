/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { expect, test, type Locator, type Page } from '@playwright/test'
import { registeredPages } from '../src/router/pages'
import { mockAdministratorSession } from './helpers/auth-session'
import { isExpectedBrowserNoise } from './helpers/browser-problems'

const pageResult = (list: unknown[]) => ({ list, total: list.length, current: 1, size: 20, pages: Math.ceil(list.length / 20) })
const schema = { type: 'object', properties: {} }

async function setup(page: Page, path: string) {
  const session = mockAdministratorSession()
  const tenant = { id: '1', name: '平台空间', code: 'PLATFORM', description: '移动端验收租户', enabled: true, revision: 1, userCount: 1 }
  const role = { id: '3', name: '业务配置者', code: 'BUSINESS', description: '配置业务流程', tenantId: '1', enabled: true, revision: 1, permissions: ['flow:read'] }
  const flow = { id: '61', code: 'customer-check', name: '客户资料校验', publishedVersion: 1 }
  const operation = { id: '81', code: 'customer-data', name: '客户数据', description: '读取客户资料', type: 'STATIC', version: 1, inputSchema: schema, outputSchema: schema, permissions: ['datasource:read'] }
  const component = { id: '77', code: 'customer-summary', name: '客户摘要', description: '整理客户资料并返回摘要', category: '客户', version: 1, inputSchema: schema, outputSchema: schema, permissions: ['component:read', 'component:use'] }
  const connection = { id: '91', name: '客户服务', type: 'HTTP', environment: 'test', enabled: true, revision: 1, config: { baseUrl: 'https://api.example.com' }, permissions: ['connection:read', 'connection:manage'] }
  const trace = { id: '5', traceId: 'trace-mobile-check', chainCode: flow.code, chainName: flow.name, chainVersion: '1', compiledHash: 'a'.repeat(64), traceStatus: 'COMPLETE', lastEventSequence: 0, success: 1, executeMode: 'debug', durationMs: 18, startTime: '2026-12-07 10:00:00', operatorName: 'alice', steps: [], graphs: [], stepTotal: 0, hasMore: false }
  const consumer = { id: '7', revision: 0, consumerCode: 'mobile-client', consumerName: '业务应用', cryptoSuite: 'RSA_AES', callbackOrigin: 'https://callback.example.com', consumerPublicKey: '', allowedChainCodes: [], ownKeySource: 'GLOBAL', enable: 1 }
  const endpoints: Record<string, unknown> = {
    '/api/auth/status': { initialized: path !== '/init', authenticated: !['/login', '/init', '/service-unavailable'].includes(path) },
    '/api/auth/me': session,
    '/api/auth/refresh': null,
    '/api/system/tenants': [tenant],
    '/api/system/tenants/resources': pageResult([{ id: flow.id, name: flow.name, type: 'FLOW', tenantId: '1', tenantName: tenant.name }]),
    '/api/system/users': pageResult([{ id: '1', username: 'alice', displayName: '系统管理员', tenantId: '1', tenantName: tenant.name, roleIds: ['3'], enabled: true, mustChangePassword: false, revision: 1 }]),
    '/api/system/roles': pageResult([role]),
    '/api/system/permissions': [{ code: 'flow:read', name: '查看流程', category: 'flow' }],
    '/api/system/permission-menus': session.menus,
    '/api/system/menus': [{ ...session.menus[0], id: 'group', name: '业务管理', type: 'DIRECTORY', children: [session.menus[0]] }],
    '/api/system/roles/3/resource-grants': [{ type: 'FLOW', resourceId: flow.id, permissions: ['flow:read'] }],
    '/api/system/resources': pageResult([{ id: flow.id, name: flow.name, type: 'FLOW' }]),
    '/api/system/audit': pageResult([{ id: '1', actorId: '1', actorName: 'alice', action: 'USER_UPDATE', resourceType: 'USER', resourceId: '1', createdAt: '2026-12-07T02:00:00Z', details: '{"name":"系统管理员"}' }]),
    '/api/engine/flows': pageResult([flow]),
    '/api/engine/flows/61/published-contract': { version: 1, inputSchema: schema, outputSchema: schema },
    '/api/engine/business-components': pageResult([component]),
    '/api/engine/business-components/77/versions': [component],
    '/api/engine/business-components/authoring': pageResult([]),
    '/api/engine/data-operations': pageResult([operation]),
    '/api/engine/data-operations/81/versions': [operation],
    '/api/engine/data-operations/authoring': pageResult([]),
    '/api/engine/connections': pageResult([connection]),
    '/api/engine/connections/91': connection,
    '/api/engine/script/list': pageResult([{ id: '3', scriptCode: 'risk-score', scriptName: '风险评分', language: 'js', enable: 1, version: 2, draftVersionNo: 2, publishedVersionNo: 1, publishStatus: 'PUBLISHED', updateTime: '2026-12-07 10:00:00' }]),
    '/api/engine/trace/list': pageResult([trace]),
    '/api/engine/trace/summary': { totalCount: 1, attentionCount: 0, failedCount: 0, slowCount: 0, abnormalCount: 0, slowThresholdMs: 500 },
    '/api/engine/trace/trace-mobile-check': trace,
    '/api/engine/metrics/overview': { totalCount: 120, successCount: 118, failCount: 2, runningCount: 0, successRate: 98.3, avgDurationMs: 18, p50DurationMs: 12, p95DurationMs: 28, p99DurationMs: 36, sampleSize: 120 },
    '/api/engine/metrics/trend': [{ bucketStart: '10:00', totalCount: 120, successRate: 98.3, avgDurationMs: 18 }],
    '/api/engine/metrics/decision-rules': [],
    '/api/engine/metrics/chain-top': [{ chainName: flow.name, totalCount: 120, successCount: 118, failCount: 2, successRate: 98.3, avgDurationMs: 18, p95DurationMs: 28 }],
    '/api/engine/metrics/node-top': [{ chainCode: flow.code, nodeId: 'risk', nodeName: '风险评分', nodeType: 'SCRIPT', failCount: 2, totalCount: 120, failRate: 1.7, avgDurationMs: 18, p95DurationMs: 28 }],
    '/api/engine/interaction-config/consumers': pageResult([consumer]),
    '/api/engine/interaction-config/consumers/7': consumer,
    '/api/engine/interaction-config/flow-choices': [{ code: flow.code, name: flow.name }],
    '/api/engine/interaction-config/keys/global': ['RSA_AES', 'SM2_SM4'].map(cryptoSuite => ({ scopeType: 'GLOBAL', scopeRef: 'GLOBAL', cryptoSuite, configured: false, masterKeyConfigured: true })),
    '/api/engine/gateway/providers': pageResult([{ id: 9, code: 'order_gateway', name: '订单网关', enabled: true, accessKey: 'test-key', instances: [{ instanceId: 'order-1', ip: '192.0.2.1', endpoint: 'https://gateway.example.com/rpc', online: true, heartbeatAt: '2026-12-07T02:00:00Z' }], actions: [{ code: 'submit', name: '提交订单', params: [] }] }])
  }
  const unexpected: string[] = []
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const pathname = new URL(route.request().url()).pathname
    if (!Object.hasOwn(endpoints, pathname)) unexpected.push(pathname)
    return route.fulfill({ json: { code: 200, msg: 'ok', data: endpoints[pathname] ?? null } })
  })
  await page.emulateMedia({ reducedMotion: 'reduce' })
  return unexpected
}

async function expectFits(page: Page) {
  await expect.poll(() => page.evaluate(width => {
    const main = document.querySelector('.app-main')
    return document.documentElement.scrollWidth <= width && (!main || main.scrollWidth <= main.clientWidth)
  }, page.viewportSize()!.width)).toBe(true)
}

async function expectOverlayFits(page: Page, overlay: Locator) {
  await overlay.evaluate(async element => {
    const container = element.closest('.el-overlay') || element
    await Promise.allSettled(container.getAnimations({ subtree: true }).map(animation => animation.finished))
  })
  await expect.poll(() => overlay.evaluate((element, viewport) => {
    const box = element.getBoundingClientRect()
    return box.x >= -1 && box.y >= -1 && box.right <= viewport.width + 1 && box.bottom <= viewport.height + 1 && element.scrollWidth <= element.clientWidth
  }, page.viewportSize()!)).toBe(true)
}

const pages = [
  ...Object.entries(registeredPages).map(([name, item]) => ({ name, path: item.path })),
  ...['login', 'init', 'service-unavailable', 'forbidden', 'account/password'].map(name => ({ name: name.replace('/', '-'), path: `/${name}` }))
]

for (const { name, path } of pages) {
  test(`responsive page audit: ${name}`, async ({ page }, info) => {
    test.skip(info.project.name !== 'mobile-chromium')
    const unexpected = await setup(page, path)
    const errors: string[] = []
    page.on('pageerror', error => { if (!isExpectedBrowserNoise(error.message)) errors.push(error.message) })
    page.on('console', message => { if (['error', 'warning'].includes(message.type()) && !isExpectedBrowserNoise(message.text())) errors.push(message.text()) })
    await page.goto(path)
    await expect(page.locator('.app-main, .auth-shell')).toBeVisible()
    await expect(page.locator('.el-loading-mask:visible')).toHaveCount(0)
    if (path === '/system/grants') {
      await page.locator('.system-toolbar .el-select').tap()
      await page.getByRole('option', { name: /业务配置者/ }).click()
      await expect(page.getByText('调整授权', { exact: true })).toBeVisible()
    }
    for (const width of [320, 390, 768, 1440]) {
      await page.setViewportSize({ width, height: 844 })
      await expectFits(page)
    }
    expect(unexpected).toEqual([])
    expect(errors).toEqual([])
  })
}

test('mobile forms and dialogs keep fields and actions inside a short viewport', async ({ page }, info) => {
  test.skip(info.project.name !== 'mobile-chromium')
  const unexpected = await setup(page, '/system/users')
  await page.setViewportSize({ width: 320, height: 480 })
  const forms = [
    ['/system/users', '新增用户'], ['/system/roles', '新增角色'], ['/system/menus', '新增菜单'], ['/system/tenants', '新增租户'],
    ['/engine/connections', '新建连接'], ['/engine/data-operations', '新建数据操作'], ['/engine/flows', '新建流程'], ['/engine/components', '新建组件']
  ]
  for (const [path, action] of forms) {
    await page.goto(path!)
    await page.getByRole('button', { name: action!, exact: true }).click()
    const dialog = page.getByRole('dialog').filter({ visible: true })
    await expect(dialog).toBeVisible()
    await expectOverlayFits(page, dialog)
    const fields = dialog.locator('input:not([type="hidden"]), textarea')
    for (const field of await fields.all()) {
      if (!await field.isVisible()) continue
      await field.focus()
      await expect(field).toBeInViewport()
    }
    await expectOverlayFits(page, dialog)
    const lastAction = dialog.locator('.el-button').last()
    await lastAction.scrollIntoViewIfNeeded()
    await expect(lastAction).toBeInViewport({ ratio: 1 })
    await expectOverlayFits(page, dialog)
    await dialog.locator('.el-drawer__close-btn, .el-dialog__headerbtn').click()
    await expect(dialog).toBeHidden()
  }
  expect(unexpected).toEqual([])
})

test('mobile detail cards retain menu hierarchy and expandable audit and gateway information', async ({ page }, info) => {
  test.skip(info.project.name !== 'mobile-chromium')
  await setup(page, '/system/menus')
  await page.setViewportSize({ width: 320, height: 700 })
  await page.goto('/system/menus')
  await expect(page.locator('.art-table__mobile-path')).toHaveText('业务管理')
  await expect(page.locator('.art-table__mobile-card')).toHaveCount(2)
  await page.goto('/system/audit')
  await page.locator('summary').click()
  await expect(page.locator('.audit-details')).toContainText('系统管理员')
  await page.goto('/engine/interaction-config')
  await page.getByRole('tab', { name: '网关注册方', exact: true }).click()
  await page.locator('.gateway-panel summary').click()
  await expect(page.getByText('192.0.2.1', { exact: true })).toBeVisible()
  await expect(page.getByText('提交订单', { exact: true })).toBeVisible()
  await expectFits(page)
})

test('mobile metric date range picker stays on screen and accepts a custom range', async ({ page }, info) => {
  test.skip(info.project.name !== 'mobile-chromium')
  await setup(page, '/engine/metrics')
  for (const height of [480, 700]) {
    await page.setViewportSize({ width: 320, height })
    await page.goto('/engine/metrics')
    await page.getByText('自定义', { exact: true }).click()
    await page.locator('.metrics-filter').getByPlaceholder('开始时间', { exact: true }).click()
    const picker = page.locator('.el-picker__popper:visible')
    await expect(picker).toBeVisible()
    await expectOverlayFits(page, picker)
    await expect(picker.getByRole('button', { name: '确定', exact: true })).toBeInViewport({ ratio: 1 })
    const dates = picker.locator('.el-date-table td.available')
    await dates.filter({ hasText: /^6$/ }).first().click()
    await dates.filter({ hasText: /^7$/ }).first().click()
    await picker.getByRole('button', { name: '确定', exact: true }).click()
    await expect(page.getByRole('button', { name: '查询', exact: true })).toBeEnabled()
    await expectFits(page)
  }
})
