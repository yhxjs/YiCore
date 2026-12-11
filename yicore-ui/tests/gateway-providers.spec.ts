/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { expect, test, type Page } from '@playwright/test'
import { mockAdministratorSession } from './helpers/auth-session'
import type { GatewayProvider } from '../src/api/engine/gateway'
const api = (data: unknown) => ({ code: 200, msg: 'ok', data })
async function setup(page: Page, readonly = false) {
  await page.route('**/api/auth/refresh', route => route.fulfill({ json: api(null) }))
  const session = mockAdministratorSession()
  if (readonly) { session.superAdmin = false; session.permissions = ['interaction:read']; session.menus = session.menus.filter(m => m.componentKey === 'EngineInteractionConfig') }
  await page.route('**/api/auth/me', r => r.fulfill({ json: api(session) }))
  await page.route('**/api/auth/status', r => r.fulfill({ json: api({ initialized: true, authenticated: true }) }))
  await page.route('**/api/engine/interaction-config/**', r => r.fulfill({ json: api(r.request().url().includes('consumers') ? { list: [], total: 0, current: 1, size: 10, pages: 0 } : []) }))
  const rows: GatewayProvider[] = [{ id: 9, revision: 1, code: 'order_gateway', name: '订单网关', description: '', enabled: true, accessKey: 'gw_test', instancesTruncated: false,
    actions: [{ code: 'submit', name: '提交订单', params: [{ name: 'orderId', label: '订单号', required: true }] }],
    instances: [{ instanceId: 'order-1', ip: '10.0.0.12', endpoint: 'http://10.0.0.12:9090/yicore/rpc', online: true, registeredAt: '2026-12-06T10:00:00Z', heartbeatAt: '2026-12-06T10:00:30Z' },
      { instanceId: 'order-2', ip: '10.0.0.13', endpoint: 'http://10.0.0.13:9090/yicore/rpc', online: false, registeredAt: '2026-12-06T10:00:00Z', heartbeatAt: '2026-12-06T09:58:00Z' }] }]
  const state = { rows, saved: false, fail: false, requests: [] as { current: number; size: number }[], delay: 0, updates: [] as Array<Record<string, unknown>> }
  await page.route('**/api/engine/gateway/providers**', async r => {
    if (state.fail) return r.fulfill({ status: 503, json: { code: 503, msg: '暂时不可用' } })
    if (r.request().method() === 'PUT') {
      const data = r.request().postDataJSON()
      state.updates.push(data)
      const provider = state.rows.find(row => row.id === Number(new URL(r.request().url()).pathname.split('/').at(-1)))!
      if (data.revision !== provider.revision) return r.fulfill({ json: { code: 409, msg: '网关配置已被其他操作修改，请关闭后重新打开配置，核对接入状态再保存', data: null } })
      Object.assign(provider, data, { revision: provider.revision + 1 })
      return r.fulfill({ json: api(null) })
    }
    if (r.request().method() === 'POST') { const data = r.request().postDataJSON(); state.rows.push({ ...data, id: 10, revision: 1, accessKey: 'gw_new', actions: [], instances: [], instancesTruncated: false }); state.saved = true; return r.fulfill({ json: api({ id: 10, revision: 1, accessKey: 'gw_new', secret: 'test-one-time-secret' }) }) }
    const params = new URL(r.request().url()).searchParams
    const current = Number(params.get('current') ?? 1), size = Number(params.get('size') ?? 10)
    state.requests.push({ current, size })
    const result = { list: state.rows.slice((current - 1) * size, current * size), total: state.rows.length, current, size, pages: Math.ceil(state.rows.length / size) }
    if (state.delay) await new Promise(resolve => setTimeout(resolve, state.delay))
    return r.fulfill({ json: api(result) })
  })
  await page.goto('/engine/interaction-config')
  await page.getByRole('tab', { name: '网关注册方', exact: true }).click()
  return state
}
test('gateway instances and credentials live together under business access', async ({ page }, info) => {
  const state = await setup(page)
  await expect(page.getByRole('heading', { name: '网关注册方', exact: true })).toBeVisible()
  if (info.project.name === 'mobile-chromium') await page.locator('.gateway-panel summary').first().click()
  else await page.locator('.gateway-panel .el-table__expand-icon').first().click()
  await expect(page.getByText('10.0.0.12', { exact: true })).toBeVisible()
  await expect(page.getByText('在线', { exact: true })).toBeVisible()
  await expect(page.getByText('离线', { exact: true })).toBeVisible()
  await expect(page.getByText('提交订单', { exact: true })).toBeVisible()
  await expect(page.getByRole('link', { name: '注册网关', exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: '新建注册方', exact: true }).click()
  await page.getByRole('textbox', { name: '网关名称', exact: true }).fill('库存网关')
  await page.getByRole('textbox', { name: '网关标识', exact: true }).fill('stock_gateway')
  await expect(page.getByRole('textbox', { name: '允许注册的实例地址', exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: '保存配置', exact: true }).click()
  await expect(page.getByRole('dialog', { name: '保存接入凭证' })).toBeVisible()
  await expect(page.getByRole('textbox', { name: 'Secret', exact: true })).toHaveValue('test-one-time-secret')
  expect(state.saved).toBe(true)
  expect(state.rows.at(-1)).toMatchObject({ code: 'stock_gateway', name: '库存网关', enabled: true })
  expect(state.rows.at(-1)).not.toHaveProperty('allowedEndpoints')
  await page.getByRole('button', { name: '已保存凭证', exact: true }).click()
  await expect(page.getByRole('textbox', { name: 'Secret', exact: true })).not.toBeVisible()
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})

test('stale gateway edits preserve input and cannot undo another administrators disablement', async ({ page }) => {
  const state = await setup(page)
  await page.getByRole('button', { name: '配置与鉴权', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '网关注册方配置', exact: true })
  await dialog.getByRole('textbox', { name: '网关名称', exact: true }).fill('我的名称修改')
  state.rows[0]!.enabled = false; state.rows[0]!.revision = 2
  await dialog.getByRole('button', { name: '保存配置', exact: true }).click()
  await expect(dialog.getByRole('alert')).toContainText('已被其他操作修改')
  await expect(dialog.getByRole('textbox', { name: '网关名称', exact: true })).toHaveValue('我的名称修改')
  expect(state.updates).toHaveLength(1)
  expect(state.updates[0]).toMatchObject({ revision: 1, enabled: true })
  expect(state.rows[0]).toMatchObject({ revision: 2, enabled: false, name: '订单网关' })
  await dialog.getByRole('button', { name: '保存配置', exact: true }).click()
  await expect.poll(() => state.updates.length).toBe(2)
  expect(state.updates[1]!.revision).toBe(1)
  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  await page.locator('.gateway-panel').getByRole('button', { name: '刷新', exact: true }).click()
  await expect(page.locator('.gateway-panel').getByText('已停用', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '配置与鉴权', exact: true }).click()
  await expect(dialog.getByRole('switch', { name: '允许接入', exact: true })).not.toBeChecked()
  await dialog.getByRole('textbox', { name: '网关名称', exact: true }).fill('核对后的名称')
  await dialog.getByRole('button', { name: '保存配置', exact: true }).click()
  await expect(dialog).toBeHidden()
  expect(state.rows[0]).toMatchObject({ revision: 3, enabled: false, name: '核对后的名称' })
})
test('read-only users can inspect instances and retry a failed refresh without editing credentials', async ({ page }) => {
  const state = await setup(page, true)
  await expect(page.getByRole('button', { name: '新建注册方' })).toHaveCount(0)
  await page.getByRole('button', { name: '查看配置', exact: true }).click()
  await expect(page.getByRole('textbox', { name: '网关名称', exact: true })).toBeDisabled()
  await expect(page.getByRole('button', { name: '重置接入密钥', exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: '关闭', exact: true }).last().click()
  state.fail = true
  await page.locator('.gateway-panel').getByRole('button', { name: '刷新', exact: true }).click()
  await expect(page.getByText('注册方与实例加载失败，请刷新重试。')).toBeVisible()
  state.fail = false
  await page.locator('.gateway-panel').getByRole('button', { name: '刷新', exact: true }).click()
  await expect(page.getByText('注册方与实例加载失败，请刷新重试。')).toHaveCount(0)
})

test('partial instance lists identify their display limit', async ({ page }, info) => {
  const state = await setup(page)
  const provider = state.rows[0]
  if (!provider) throw new Error('gateway fixture is missing')
  provider.instancesTruncated = true
  await page.locator('.gateway-panel').getByRole('button', { name: '刷新', exact: true }).click()
  await expect(page.getByText('1 / 2（部分）', { exact: true })).toBeVisible()
  if (info.project.name === 'mobile-chromium') await page.locator('.gateway-panel summary').first().click()
  else await page.locator('.gateway-panel .el-table__expand-icon').first().click()
  await expect(page.getByText('仅展示最近 200 个实例，在线实例优先。下方数量仅统计已展示实例；调用路由仍使用全部在线实例。', { exact: true })).toBeVisible()
})

test('gateway pagination bounds page requests and recovers from a failed page load', async ({ page }, info) => {
  const state = await setup(page)
  const original = state.rows[0]!
  state.rows = Array.from({ length: 25 }, (_, index) => ({ ...original, id: index + 1, code: `gateway_${index + 1}`, name: `分页网关 ${index + 1}` }))
  const panel = page.locator('.gateway-panel')
  await panel.getByRole('button', { name: '刷新', exact: true }).click()
  await expect(panel.getByText('分页网关 1', { exact: true })).toBeVisible()
  await expect(panel.getByText('分页网关 11', { exact: true })).toHaveCount(0)
  state.delay = 300
  await panel.locator('.btn-next').click()
  await expect(panel.locator('.btn-next')).toBeDisabled()
  await expect(panel.getByText('分页网关 11', { exact: true })).toBeVisible()
  await expect(panel.getByText('分页网关 1', { exact: true })).toHaveCount(0)
  expect(state.requests.at(-1)).toEqual({ current: 2, size: 10 })
  state.delay = 0; state.fail = true
  await panel.locator('.btn-next').click()
  await expect(panel.getByRole('alert')).toContainText('加载失败')
  await expect(panel.getByText('分页网关 11', { exact: true })).toHaveCount(0)
  state.fail = false
  await panel.getByRole('button', { name: '刷新', exact: true }).click()
  await expect(panel.getByText('分页网关 21', { exact: true })).toBeVisible()
  expect(state.requests.at(-1)).toEqual({ current: 3, size: 10 })
  if (info.project.name === 'chromium') {
    await expect(panel.getByRole('combobox', { name: '每页条数' })).toBeVisible()
    await panel.locator('.art-table__page-size').click()
    await page.getByRole('option', { name: '20 条/页', exact: true }).click()
    await expect(panel.getByText('分页网关 1', { exact: true })).toBeVisible()
    await expect(panel.getByText('分页网关 20', { exact: true })).toBeVisible()
    expect(state.requests.at(-1)).toEqual({ current: 1, size: 20 })
  } else await expect(panel.getByRole('status')).toContainText('3 / 3 页')
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await panel.locator('.art-table__pagination').scrollIntoViewIfNeeded()
  await expect(page.getByText('暂时不可用', { exact: true })).not.toBeVisible()
})

test('gateway pending operation and one-time secret block dialog, tabs and reload', async ({ page }, info) => {
  test.skip(info.project.name !== 'chromium', 'browser beforeunload coverage runs once')
  await setup(page)
  let release!: () => void, pending = false
  const response = new Promise<void>(resolve => { release = resolve })
  await page.route('**/api/engine/gateway/providers**', async route => {
    if (route.request().method() === 'POST') { pending = true; await response; return route.fulfill({ json: api({ id: 1, accessKey: 'test-access', secret: 'E2E_ONE_TIME_SECRET' }) }) }
    return route.fulfill({ json: api({ list: [], total: 0, current: 1, size: 10, pages: 0 }) })
  })
  try {
    await page.getByRole('button', { name: '新建注册方', exact: true }).click()
    const config = page.getByRole('dialog', { name: '新建网关注册方' })
    await config.getByRole('textbox', { name: '网关名称' }).fill('测试网关'); await config.getByRole('textbox', { name: '网关标识' }).fill('e2e')
    await config.getByRole('button', { name: '保存配置' }).click(); await expect.poll(() => pending).toBe(true)
    await config.locator('.el-dialog__headerbtn').click(); await expect(config).toBeVisible()
    await page.keyboard.press('Escape'); await expect(config).toBeVisible()
    await page.getByRole('tab', { name: '使用方配置' }).click({ force: true }); await expect(page.getByRole('tab', { name: '网关注册方' })).toHaveAttribute('aria-selected', 'true')
    release()
    const secret = page.getByRole('textbox', { name: 'Secret', exact: true }); await expect(secret).toHaveValue('E2E_ONE_TIME_SECRET')
    await page.getByRole('tab', { name: '使用方配置' }).click({ force: true }); await expect(secret).toHaveValue('E2E_ONE_TIME_SECRET')
    const unload = page.waitForEvent('dialog')
    await page.evaluate(() => { setTimeout(() => window.location.reload(), 0) })
    const dialog = await unload; expect(dialog.type()).toBe('beforeunload'); await dialog.dismiss()
    await expect(secret).toHaveValue('E2E_ONE_TIME_SECRET')
    await page.getByRole('button', { name: '已保存凭证', exact: true }).click()
    await page.getByRole('tab', { name: '使用方配置' }).click(); await expect(page.getByRole('tab', { name: '使用方配置' })).toHaveAttribute('aria-selected', 'true')
  } finally { release() }
})
