/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { test, expect, type Page, type Route } from '@playwright/test'
import { mockAdministratorSession } from './helpers/auth-session'
import type { Connection, ConnectionRequest, OperationDraft, OperationRequest, OperationContract } from '../src/api/engine/data-access'
async function setup(page: Page, author = true) {
  const session = mockAdministratorSession(); session.superAdmin = author; session.permissions = author ? [] : ['datasource:read']
  session.menus = [{ id: 'data', parentId: null, code: 'data', name: '数据操作', type: 'PAGE', componentKey: 'EngineDataOperations', permission: 'datasource:read', icon: '', order: 1, enabled: true, visible: true, revision: 1, children: [] },
    ...(author ? [{ id: 'connections', parentId: null, code: 'connections', name: '数据连接', type: 'PAGE' as const, componentKey: 'EngineConnections', permission: 'connection:read', icon: '', order: 2, enabled: true, visible: true, revision: 1, children: [] }] : [])]
  const contract: OperationContract = { id: '801', code: 'customers', name: '客户样例', description: '获取客户资料', type: 'STATIC', version: 1, definitionHash: 'a'.repeat(64), inputSchema: { type: 'object', properties: {} }, outputSchema: { type: 'object', properties: { data: { type: 'object', properties: { name: { type: 'string' } } } }, required: ['data'] }, permissions: author ? ['datasource:read', 'datasource:manage', 'datasource:publish', 'datasource:test'] : ['datasource:read'] }
  const draft: OperationDraft = { id: '801', revision: 2, publishedVersion: 1, permissions: contract.permissions, draft: { code: contract.code, name: contract.name, description: contract.description, type: contract.type, definition: { data: { name: 'Ada' } }, inputSchema: contract.inputSchema, outputSchema: contract.outputSchema, revision: 2 } }
  const connection: Connection = { id: '901', name: '客户数据库', type: 'MYSQL', environment: 'test', config: { host: 'db.example.com', port: 3306, database: 'customers', username: 'reader', sslMode: 'VERIFY_IDENTITY' }, revision: 1, enabled: true, hasCredentials: true, permissions: ['connection:read', 'connection:manage', 'connection:test', 'connection:use'] }
  const state = { draft, contract, connection, savedConnection: undefined as ConnectionRequest | undefined, saved: 0, published: 0, previews: [] as { live: boolean }[], authorReads: 0 }
  await page.route('**/api/**', route => {
    const path = new URL(route.request().url()).pathname, method = route.request().method()
    const reply = (data: unknown) => route.fulfill({ json: { code: 200, msg: 'ok', data } })
    if (path === '/api/auth/status') return reply({ initialized: true, authenticated: true })
    if (path === '/api/auth/me') return reply(session)
    if (path === '/api/auth/refresh') return reply(null)
    if (path === '/api/engine/connections') return reply({ list: [state.connection], total: 1, current: 1, size: 20, pages: 1 })
    if (path === '/api/engine/connections/901' && method === 'GET') return reply(state.connection)
    if (path === '/api/engine/connections/901' && method === 'PUT') { state.savedConnection = route.request().postDataJSON() as ConnectionRequest; state.connection = { ...state.connection, ...state.savedConnection, revision: 2 }; return reply('901') }
    if (path === '/api/engine/data-operations') return reply({ list: [state.contract], total: 1, current: 1, size: 20, pages: 1 })
    if (path === '/api/engine/data-operations/authoring') { state.authorReads++; return reply({ list: [state.draft], total: 1, current: 1, size: 20, pages: 1 }) }
    if (path === '/api/engine/data-operations/801/authoring') { state.authorReads++; return reply(state.draft) }
    if (path === '/api/engine/data-operations/801/versions') return reply([state.contract])
    if (path === '/api/engine/data-operations/801' && method === 'PUT') { state.draft = { ...state.draft, draft: route.request().postDataJSON() as OperationRequest, revision: state.draft.revision + 1 }; state.saved++; return reply('801') }
    if (path === '/api/engine/data-operations/801/publish') { state.published++; state.draft.publishedVersion = 2; state.draft.revision++; return reply({ ...state.contract, version: 2 }) }
    if (path === '/api/engine/data-operations/801/preview') { state.previews.push(route.request().postDataJSON() as { live: boolean }); return reply({ success: true, output: { data: state.draft.draft.definition.data }, inferredSchema: state.contract.outputSchema, durationMs: 2, connectionRevision: null, message: '预览完成' }) }
    return route.fulfill({ status: 404, json: { code: 404, msg: '测试未定义请求' } })
  })
  return state
}
for (const kind of ['connection', 'operation'] as const) {
  const connection = kind === 'connection'
  const path = connection ? '/engine/connections' : '/engine/data-operations'
  const previous = connection ? '/engine/data-operations' : '/engine/connections'
  async function openEditor(page: Page) {
    await page.goto(previous)
    await expect(page.getByRole('heading', { name: connection ? '数据操作' : '数据连接', exact: true })).toBeVisible()
    const navigation = page.getByRole('button', { name: '打开导航', exact: true })
    if (await navigation.isVisible()) await navigation.click()
    await page.getByRole('menuitem', { name: connection ? '数据连接' : '数据操作', exact: true }).click()
    if (!connection) await page.getByRole('tab', { name: '操作开发' }).click()
    await page.getByRole('button', { name: connection ? '查看与配置' : '配置与发布' }).click()
    return page.getByRole('textbox', { name: connection ? '连接名称' : '数据操作名称', exact: true })
  }
  async function browserExitBlocked(page: Page) {
    return page.evaluate(() => {
      const event = new Event('beforeunload', { cancelable: true })
      window.dispatchEvent(event)
      return event.defaultPrevented
    })
  }

  test(`${kind} protects data editor navigation and refresh until saved`, async ({ page }) => {
    await setup(page)
    const field = await openEditor(page)
    expect(await browserExitBlocked(page)).toBe(false)
    await field.fill('尚未保存的修改')
    expect(await browserExitBlocked(page)).toBe(true)
    await page.evaluate(() => window.history.back())
    await expect(page.getByText('未保存修改', { exact: true })).toBeVisible()
    await page.getByRole('button', { name: '继续编辑', exact: true }).click()
    await expect(page).toHaveURL(new RegExp(`${path}$`))
    await expect(field).toHaveValue('尚未保存的修改')
    const refreshDialog = page.waitForEvent('dialog')
    await page.evaluate(() => { setTimeout(() => window.location.reload(), 0) })
    const dialog = await refreshDialog
    expect(dialog.type()).toBe('beforeunload')
    await dialog.dismiss()
    await expect(field).toHaveValue('尚未保存的修改')
    await page.getByRole('button', { name: connection ? '保存连接' : '保存配置', exact: true }).click()
    if (connection) await expect(field).toBeHidden()
    else await expect(page.getByText('草稿已保存 · 已发布 v1', { exact: true })).toBeVisible()
    await expect.poll(() => browserExitBlocked(page)).toBe(false)
    await page.evaluate(() => window.history.back())
    await expect(page).toHaveURL(new RegExp(`${previous}$`))
  })

  test(`${kind} discards data editor changes only after confirmation`, async ({ page }) => {
    const state = await setup(page)
    const field = await openEditor(page)
    await field.fill('明确放弃的修改')
    await page.evaluate(() => window.history.back())
    await page.getByRole('button', { name: '放弃修改', exact: true }).click()
    await expect(page).toHaveURL(new RegExp(`${previous}$`))
    expect(state.saved).toBe(0)
    expect(state.savedConnection).toBeUndefined()
    expect(await browserExitBlocked(page)).toBe(false)
  })

  test(`${kind} blocks navigation during saving and releases an expired session`, async ({ page }) => {
    await setup(page)
    const field = await openEditor(page)
    let pending: Route | undefined
    await page.route(`**/api/engine/${connection ? 'connections/901' : 'data-operations/801'}`, route => { pending = route })
    await field.fill('正在保存的修改')
    await page.getByRole('button', { name: connection ? '保存连接' : '保存配置', exact: true }).click()
    await expect.poll(() => !!pending).toBe(true)
    expect(await browserExitBlocked(page)).toBe(true)
    await page.evaluate(() => window.history.back())
    await expect(page.locator('.el-message--warning')).toContainText('操作尚未完成')
    await expect(page).toHaveURL(new RegExp(`${path}$`))
    await page.route('**/api/auth/status', route => route.fulfill({ json: { code: 200, data: { initialized: true, authenticated: false } } }))
    await pending!.fulfill({ status: 401, json: { code: 401, msg: '会话已过期', data: null } })
    await expect(page.getByRole('heading', { name: '登录', exact: true })).toBeVisible()
    expect(await browserExitBlocked(page)).toBe(false)
    await expect(page.getByText('未保存修改', { exact: true })).toHaveCount(0)
  })
}

test('connection edit keeps omitted credentials and uses resource permissions', async ({ page }) => {
  const state = await setup(page)
  await page.goto('/engine/connections'); await page.getByRole('button', { name: '查看与配置' }).click()
  await expect(page.getByRole('textbox', { name: '数据库密码' })).toHaveCount(0)
  await expect(page.getByText('此连接已保存凭证。勾选更新后会替换原凭证。')).toBeVisible()
  await page.getByRole('textbox', { name: '连接名称', exact: true }).fill('客户数据库新版')
  await page.getByRole('button', { name: '保存连接' }).click()
  await expect.poll(() => state.savedConnection?.name).toBe('客户数据库新版')
  expect(state.savedConnection?.config).not.toHaveProperty('password')
  expect(state.savedConnection?.revision).toBe(1)
})
test('developer previews saved samples and explicitly publishes a new operation version', async ({ page }) => {
  const state = await setup(page); const errors: string[] = []; page.on('pageerror', e => errors.push(e.message))
  await page.goto('/engine/data-operations'); await page.getByRole('tab', { name: '操作开发' }).click(); await page.getByRole('button', { name: '配置与发布' }).click()
  await page.getByRole('textbox', { name: '静态 JSON 数据' }).fill('{"name":"Grace"}')
  await expect(page.getByRole('button', { name: '发布新版本' })).toBeDisabled()
  await page.getByRole('button', { name: '保存配置', exact: true }).click(); await expect.poll(() => state.saved).toBe(1)
  await page.getByRole('tab', { name: '样例与预览' }).click(); await page.getByRole('button', { name: '预览数据' }).click()
  await expect(page.locator('.preview-output')).toContainText('Grace'); expect(state.previews[0]?.live).toBe(false)
  await page.getByRole('button', { name: '发布新版本' }).click(); await expect.poll(() => state.published).toBe(1)
  await expect(page.getByText('草稿已保存 · 已发布 v2')).toBeVisible(); expect(errors).toEqual([])
})
test('consumer sees contracts without requesting private operation authoring', async ({ page }) => {
  const state = await setup(page, false)
  await page.goto('/engine/data-operations'); await expect(page.getByRole('button', { name: '新建数据操作' })).toHaveCount(0)
  await expect(page.getByRole('tab', { name: '操作开发' })).toHaveCount(0)
  await page.getByRole('button', { name: '查看字段' }).click(); await expect(page.getByRole('heading', { name: '输出字段' })).toBeVisible()
  expect(state.authorReads).toBe(0); await expect(page.getByRole('textbox', { name: '查询 SQL' })).toHaveCount(0)
})

test('developer binds a business idempotency key before configuring bounded HTTP retries', async ({ page }) => {
  const state = await setup(page)
  state.connection.type = 'HTTP'; state.connection.config = { baseUrl: 'https://orders.example.com' }
  state.draft.draft.type = 'HTTP'; state.draft.draft.connectionId = '901'; state.draft.draft.definition = { path: '/orders', method: 'POST' }
  state.draft.draft.inputSchema = { type: 'object', properties: { orderKey: { type: 'string' } }, required: ['orderKey'] }
  await page.goto('/engine/data-operations'); await page.getByRole('tab', { name: '操作开发' }).click(); await page.getByRole('button', { name: '配置与发布' }).click()
  await page.locator('.el-form-item').filter({ has: page.getByRole('spinbutton', { name: 'HTTP 最多重试次数' }) }).getByRole('button', { name: '增加数值' }).click({ clickCount: 2 })
  await page.getByText('外部接口支持业务幂等键', { exact: true }).click()
  await page.getByRole('combobox', { name: '业务幂等键来源' }).press('ArrowDown'); await page.getByRole('option', { name: 'orderKey', exact: true }).click()
  await page.getByRole('button', { name: '保存配置', exact: true }).click(); await expect.poll(() => state.saved).toBe(1)
  expect(state.draft.draft.definition.maxRetries).toBe(2)
  expect(state.draft.draft.definition.idempotency).toEqual({ header: 'Idempotency-Key', inputField: 'orderKey' })
})

test('closing a loading operation cancels its request and preserves the next edit session', async ({ page }) => {
  const state = await setup(page)
  const second: OperationDraft = { ...state.draft, id: '802', draft: { ...state.draft.draft, code: 'second', name: '第二个操作' } }
  await page.route('**/api/engine/data-operations/authoring*', route => route.fulfill({ json: { code: 200, data: { list: [state.draft, second], total: 2, current: 1, size: 20, pages: 1 } } }))
  let releaseFirst: Route | undefined
  await page.route('**/api/engine/data-operations/801/authoring', route => { releaseFirst = route })
  let saved: OperationRequest | undefined
  await page.route('**/api/engine/data-operations/802/authoring', route => route.fulfill({ json: { code: 200, data: second } }))
  await page.route('**/api/engine/data-operations/802', route => {
    saved = route.request().postDataJSON() as OperationRequest
    second.draft = saved; second.revision++
    return route.fulfill({ json: { code: 200, data: '802' } })
  })
  await page.goto('/engine/data-operations')
  await page.getByRole('tab', { name: '操作开发' }).click()
  await page.getByRole('button', { name: '配置与发布' }).nth(0).click()
  await expect.poll(() => !!releaseFirst).toBe(true)
  await page.getByRole('button', { name: '关闭', exact: true }).click()
  await expect.poll(() => releaseFirst?.request().failure()?.errorText).toBeTruthy()
  await page.getByRole('button', { name: '配置与发布' }).nth(1).click()
  const name = page.getByRole('textbox', { name: '数据操作名称', exact: true })
  await name.fill('第二个操作已编辑')
  await releaseFirst!.fulfill({ json: { code: 200, data: state.draft } })
  await expect(name).toHaveValue('第二个操作已编辑')
  await expect(page.getByText('有未保存修改', { exact: false })).toBeVisible()
  await page.getByRole('button', { name: '保存配置', exact: true }).click()
  await expect.poll(() => saved?.name).toBe('第二个操作已编辑')
  expect(state.saved).toBe(0)
})

test('switching connections cancels the old load and preserves the current save target', async ({ page }) => {
  const state = await setup(page)
  const second = { ...state.connection, id: '902', name: '第二个连接' }
  await page.route('**/api/engine/connections?*', route => route.fulfill({ json: { code: 200, data: { list: [state.connection, second], total: 2, current: 1, size: 20, pages: 1 } } }))
  let first: Route | undefined, saved: ConnectionRequest | undefined
  await page.route('**/api/engine/connections/901', route => { first = route })
  await page.route('**/api/engine/connections/902', route => {
    if (route.request().method() === 'PUT') { saved = route.request().postDataJSON() as ConnectionRequest; return route.fulfill({ json: { code: 200, data: '902' } }) }
    return route.fulfill({ json: { code: 200, data: second } })
  })
  await page.goto('/engine/connections')
  await page.getByRole('button', { name: '查看与配置' }).nth(0).click()
  await expect.poll(() => !!first).toBe(true)
  await page.getByRole('button', { name: '查看与配置' }).nth(1).click()
  const name = page.getByRole('textbox', { name: '连接名称', exact: true })
  await expect(name).toHaveValue('第二个连接')
  await expect.poll(() => first?.request().failure()?.errorText).toBeTruthy()
  await name.fill('第二个连接已编辑')
  await first!.fulfill({ json: { code: 200, data: state.connection } })
  await expect(name).toHaveValue('第二个连接已编辑')
  await page.getByRole('button', { name: '保存连接' }).click()
  await expect.poll(() => saved?.name).toBe('第二个连接已编辑')
})

test('closing a contract cancels its versions and cannot replace the next operation history', async ({ page }) => {
  const state = await setup(page, false)
  const second = { ...state.contract, id: '802', code: 'second', name: '第二个操作', version: 2 }
  await page.route('**/api/engine/data-operations?*', route => route.fulfill({ json: { code: 200, data: { list: [state.contract, second], total: 2, current: 1, size: 20, pages: 1 } } }))
  let first: Route | undefined
  await page.route('**/api/engine/data-operations/801/versions', route => { first = route })
  await page.route('**/api/engine/data-operations/802/versions', route => route.fulfill({ json: { code: 200, data: [second, { ...second, version: 1, name: '第二个操作旧版' }] } }))
  await page.goto('/engine/data-operations')
  await page.getByRole('button', { name: '查看字段' }).nth(0).click()
  await expect.poll(() => !!first).toBe(true)
  await page.getByRole('button', { name: '关闭此对话框' }).click()
  await expect.poll(() => first?.request().failure()?.errorText).toBeTruthy()
  await page.getByRole('button', { name: '查看字段' }).nth(1).click()
  await expect(page.getByRole('heading', { name: '第二个操作', exact: true })).toBeVisible()
  await first!.fulfill({ json: { code: 200, data: [state.contract] } })
  await page.getByRole('combobox', { name: '数据操作历史版本' }).press('ArrowDown')
  await page.getByRole('option', { name: 'v1', exact: true }).click()
  await expect(page.getByRole('heading', { name: '第二个操作旧版', exact: true })).toBeVisible()
})

for (const budgets of [undefined, { maxResultBytes: 4096, maxColumnBytes: 1024 }]) {
  test(`renaming a MySQL operation preserves ${budgets ? 'explicit' : 'default'} byte budgets`, async ({ page }) => {
    const state = await setup(page)
    state.draft.draft.type = 'MYSQL'; state.draft.draft.connectionId = '901'
    const definition = { sql: 'SELECT 1 AS value', single: true, maxRows: 10, ...budgets }
    state.draft.draft.definition = definition
    await page.goto('/engine/data-operations')
    await page.getByRole('tab', { name: '操作开发' }).click()
    await page.getByRole('button', { name: '配置与发布' }).click()
    await page.getByRole('textbox', { name: '数据操作名称', exact: true }).fill('改名后的查询')
    await page.getByRole('button', { name: '保存配置', exact: true }).click()
    await expect.poll(() => state.saved).toBe(1)
    expect(state.draft.draft.definition).toEqual(definition)
  })
}
