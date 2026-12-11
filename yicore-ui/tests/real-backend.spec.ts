/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { randomUUID } from 'node:crypto'
import { expect, test, type APIResponse } from '@playwright/test'

interface ApiEnvelope<T> {
  code: number
  msg?: string
  data: T
}

async function readData<T>(response: Pick<APIResponse, 'ok' | 'status' | 'json'>): Promise<T> {
  const envelope = await response.json() as ApiEnvelope<T>
  expect(response.ok(), `HTTP ${response.status()}: ${envelope.msg ?? ''}`).toBe(true)
  expect(envelope.code, envelope.msg).toBe(200)
  return envelope.data
}

test('real backend: publish flows and enforce tenant, user, role and menu permissions', async ({ page, request }) => {
  test.setTimeout(150_000)
  const bootstrapToken = process.env.YICORE_BOOTSTRAP_TOKEN
  if (!bootstrapToken) throw new Error('YICORE_BOOTSTRAP_TOKEN is required for the real backend smoke test')

  const status = await readData<{ initialized: boolean }>(await request.get('/api/auth/status'))
  expect(status.initialized).toBe(false)

  const password = 'E2eStrongPass-2026!'
  await page.goto('/init')
  await page.getByLabel('初始化凭证').fill(bootstrapToken)
  await page.getByLabel('用户名').fill('e2e-admin')
  await page.getByLabel('密码', { exact: true }).fill(password)
  await page.getByLabel('确认密码').fill(password)
  await page.getByRole('button', { name: '完成初始化' }).click()
  await expect(page).toHaveURL(/\/login(?:\?|$)/)

  await page.getByLabel('用户名').fill('e2e-admin')
  await page.getByLabel('密码').fill(password)
  const loginResponse = page.waitForResponse(response => response.url().endsWith('/api/auth/login'))
  await page.getByRole('button', { name: '登录' }).click()
  // 页面登录走浏览器契约：响应体不含 token，会话仅经 HttpOnly Cookie；
  // 此处只断言页面登录成功并跳转。
  const browserLogin = await readData<{ username: string }>(await loginResponse)
  expect(browserLogin.username).toBe('e2e-admin')
  expect(browserLogin).not.toHaveProperty('token')
  await expect(page).toHaveURL(/\/engine\/flows(?:\?|$)/)
  expect((await page.context().cookies()).find(cookie => cookie.name === 'yicore_token')?.httpOnly)
    .toBe(true)
  expect(await page.evaluate(() => document.cookie.includes('yicore_token='))).toBe(false)

  // 程序化 API 调用按后端契约显式以 client=api 登录获取 Bearer token
  // （浏览器页面登录不返回 token，见 AuthController 契约注释）。
  const apiLogin = await request.post('/api/auth/login?client=api', {
    data: { username: 'e2e-admin', password }
  })
  const { token } = await readData<{ token: string }>(apiLogin)
  expect(token).toBeTruthy()

  const headers = { Authorization: `Bearer ${token}` }
  const componentCode = `clean-${randomUUID().slice(0, 12)}`
  await page.goto('/engine/components')
  await page.getByRole('button', { name: '新建组件', exact: true }).click()
  await page.getByLabel('组件名称', { exact: true }).fill('姓名标准化组件')
  await page.getByLabel('组件编码', { exact: true }).fill(componentCode)
  const createdComponent = page.waitForResponse(r => r.url().endsWith('/api/engine/business-components') && r.request().method() === 'POST')
  await page.getByRole('button', { name: '创建并编排规则' }).click()
  const componentId = await readData<string>(await createdComponent)
  await page.getByRole('navigation', { name: '节点列表', exact: true }).getByRole('button', { name: /^组件输入（/ }).click()
  await page.getByRole('textbox', { name: '组件输入新字段名' }).fill('name')
  await page.getByRole('button', { name: '添加字段', exact: true }).click()
  await page.getByRole('button', { name: '清洗与映射', exact: true }).click()
  await page.getByRole('textbox', { name: '步骤名称' }).fill('姓名清洗')
  await page.getByRole('textbox', { name: '映射输出新字段名' }).fill('cleaned')
  await page.getByRole('button', { name: '添加字段', exact: true }).click()
  await page.getByRole('combobox', { name: 'cleaned来源方式' }).press('ArrowDown')
  await page.getByRole('option', { name: '引用字段', exact: true }).click()
  await page.getByRole('combobox', { name: 'cleaned来源字段' }).press('ArrowDown')
  await page.getByRole('option', { name: '组件输入 / name（文本）', exact: true }).click()
  for (const transform of ['去除首尾空白', '转大写']) {
    await page.getByRole('combobox', { name: 'cleaned添加处理' }).press('ArrowDown')
    await page.getByRole('option', { name: transform, exact: true }).click()
  }
  await page.getByRole('combobox', { name: '下一步', exact: true }).press('ArrowDown'); await page.getByRole('option', { name: '组件输出', exact: true }).click()
  await page.locator('.node-list button').filter({ hasText: '组件输入' }).click()
  await page.getByRole('combobox', { name: '下一步', exact: true }).press('ArrowDown'); await page.getByRole('option', { name: '姓名清洗', exact: true }).click()
  await page.getByRole('navigation', { name: '节点列表', exact: true }).getByRole('button', { name: /^组件输出（/ }).click()
  await page.getByRole('textbox', { name: '组件输出新字段名' }).fill('greeting')
  await page.getByRole('button', { name: '添加字段', exact: true }).click()
  await page.getByRole('combobox', { name: 'greeting来源方式' }).press('ArrowDown')
  await page.getByRole('option', { name: '引用字段', exact: true }).click()
  await page.getByRole('combobox', { name: 'greeting来源字段' }).press('ArrowDown')
  await page.getByRole('option', { name: '姓名清洗 / cleaned（文本）', exact: true }).click()
  const savedDraft = page.waitForResponse(response => response.url().endsWith(`/business-components/${componentId}`) && response.request().method() === 'PUT')
  await page.getByRole('button', { name: '保存草稿', exact: true }).click()
  await readData(await savedDraft)
  await expect(page.getByRole('status').filter({ hasText: /^草稿已保存$/ })).toBeVisible()
  await page.getByRole('button', { name: '样例试跑', exact: true }).click()
  const componentPreview = page.getByRole('dialog', { name: '样例试跑' })
  await componentPreview.getByRole('combobox', { name: 'name的填写方式' }).press('ArrowDown')
  await page.getByRole('option', { name: '填写值', exact: true }).click()
  await componentPreview.getByRole('textbox', { name: 'name', exact: true }).fill('  Ada  ')
  await componentPreview.getByRole('button', { name: '运行样例' }).click()
  await expect(componentPreview.getByLabel('组件输出结果')).toContainText('ADA')
  await componentPreview.getByRole('textbox', { name: '回归样例名称' }).fill('姓名清洗')
  const savedCase = page.waitForResponse(r => r.url().endsWith(`/business-components/${componentId}/rules/test-cases`) && r.request().method() === 'POST')
  await componentPreview.getByRole('button', { name: '保存回归样例' }).click()
  await readData(await savedCase)
  await componentPreview.press('Escape')
  await page.getByRole('button', { name: '更多操作', exact: true }).click()
  await page.getByRole('menuitem', { name: '校验规则', exact: true }).click()
  await expect(page.getByRole('button', { name: '发布组件', exact: true })).toBeEnabled()
  await page.getByRole('button', { name: '发布组件', exact: true }).click()
  await expect(page.getByRole('status').filter({ hasText: '草稿已保存 · 已发布 v1' })).toBeVisible()
  const directComponent = await readData<{ success: boolean; output: Record<string, unknown> }>(await request.post(`/api/engine/business-components/${componentId}/versions/1/execute`, { headers, data: { input: { name: '  Bea  ' } } }))
  expect(directComponent.success).toBe(true)
  expect(directComponent.output).toEqual({ greeting: 'BEA' })
  expect((await request.get(`/api/engine/flows/${componentId}`, { headers })).status()).toBe(403)

  const chainName = `smoke-${randomUUID().slice(0, 12)}`
  const flowDocument = { documentVersion: '2.0', inputSchema: { type: 'object', properties: {} }, outputSchema: { type: 'object', properties: {} },
    nodes: [{ id: 'start', kind: 'START', name: '开始', x: 80, y: 120, inputs: {} }, { id: 'end', kind: 'END', name: '结束', x: 320, y: 120, inputs: {} }],
    edges: [{ id: 'start-end', source: 'start', target: 'end' }] }
  const componentFlowDocument = { documentVersion: '2.0', inputSchema: { type: 'object', properties: {} }, outputSchema: { type: 'object', properties: { greeting: { type: 'string' } } },
    nodes: [{ id: 'start', kind: 'START', name: '开始', x: 80, y: 120, inputs: {} },
      { id: 'clean', kind: 'COMPONENT', name: '标准化姓名', x: 240, y: 120, componentCode, componentVersion: 1, inputs: { name: { kind: 'CONSTANT', value: '  Bea  ' } } },
      { id: 'end', kind: 'END', name: '结束', x: 400, y: 120, inputs: { greeting: { kind: 'NODE', nodeId: 'clean', path: ['greeting'] } } }],
    edges: [{ id: 'start-clean', source: 'start', target: 'clean' }, { id: 'clean-end', source: 'clean', target: 'end' }] }
  const id = await readData<string>(await request.post('/api/engine/flows', { headers, data: { name: chainName, document: componentFlowDocument } }))
  expect(id).toMatch(/^\d+$/)
  const chain = await readData<{ id: string; code: string; revision: number }>(await request.get(`/api/engine/flows/${id}`, { headers }))
  const validation = await readData<{ success: boolean; revision: number; version: number; documentHash: string; compiledHash: string }>(
    await request.post(`/api/engine/flows/${id}/validate`, { headers, data: { revision: chain.revision } }))
  expect(validation.success).toBe(true)
  await readData(await request.post(`/api/engine/flows/${id}/publish`, { headers,
    data: { revision: validation.revision, version: validation.version, documentHash: validation.documentHash, compiledHash: validation.compiledHash } }))
  const published = await readData<{ version: number }>(await request.get(`/api/engine/flows/${id}/published-contract`, { headers }))
  expect(published.version).toBe(validation.version)

  const execution = await readData<{ traceId: string; success: boolean; data: Record<string, unknown> }>(
    await request.post('/api/engine/execute/debug', {
      headers,
      data: { chainName: chain.code, params: {} }
    })
  )
  expect(execution.traceId).toBeTruthy()
  expect(execution.success).toBe(true)
  expect(execution.data).toEqual({ greeting: 'BEA' })
  const trace = await readData<{ traceId: string; chainName: string }>(
    await request.get(`/api/engine/trace/${execution.traceId}`, { headers })
  )
  expect(trace.traceId).toBe(execution.traceId)
  expect(trace.chainName).toBe(chain.code)

  const browserStatus = await readData<{ initialized: boolean; authenticated: boolean }>(
    await page.request.get('/api/auth/status')
  )
  expect(browserStatus).toEqual({ initialized: true, authenticated: true })
  await page.goto(`/engine/trace?traceId=${encodeURIComponent(execution.traceId)}`)
  await expect(page.locator(`[data-testid="trace-row"][data-trace-id="${execution.traceId}"]`))
    .toBeVisible()

  // Exercise the business editor against the actual API/DTO/compiler, without route mocks.
  await page.goto('/engine/flows')
  await page.getByRole('button', { name: '新建流程', exact: true }).click()
  await page.getByRole('textbox', { name: '新流程名称' }).fill('真实业务画布验收')
  await page.getByRole('button', { name: '创建并打开' }).click()
  await expect(page.getByRole('heading', { name: '真实业务画布验收' })).toBeVisible()
  await page.getByRole('navigation', { name: '节点列表', exact: true }).getByRole('button', { name: /^流程输入（/ }).click()
  await page.getByRole('textbox', { name: '流程输入新字段名' }).fill('name')
  await page.getByRole('button', { name: '添加字段', exact: true }).click()
  await page.getByRole('combobox', { name: '下一步', exact: true }).press('ArrowDown'); await page.getByRole('option', { name: '流程输出', exact: true }).click()
  await page.getByRole('navigation', { name: '节点列表', exact: true }).getByRole('button', { name: /^流程输出（/ }).click()
  await page.getByRole('textbox', { name: '流程输出新字段名' }).fill('name')
  await page.getByRole('button', { name: '添加字段', exact: true }).click()
  await page.getByRole('combobox', { name: 'name来源方式' }).press('ArrowDown')
  await page.getByRole('option', { name: '引用字段', exact: true }).click()
  await page.getByRole('combobox', { name: 'name来源字段' }).press('ArrowDown')
  await page.getByRole('option', { name: /流程输入 \/ name（文本）/ }).click()
  await page.getByRole('combobox', { name: 'name添加处理' }).press('ArrowDown')
  await page.getByRole('option', { name: '去除首尾空白', exact: true }).click()
  await page.getByRole('button', { name: '保存草稿', exact: true }).click()
  await expect(page.getByRole('status')).toHaveText('草稿已保存')
  await page.getByRole('button', { name: '校验流程', exact: true }).click()
  await expect(page.getByText('校验通过，可发布当前已保存的流程。')).toBeVisible()
  await page.getByRole('button', { name: '发布流程', exact: true }).click()
  await expect(page.getByRole('status')).toHaveText(/草稿已保存 · 已发布 v\d+/)
  await page.getByRole('button', { name: '样例试跑', exact: true }).click()
  await page.getByRole('combobox', { name: 'name的填写方式' }).press('ArrowDown')
  await page.getByRole('option', { name: '填写值', exact: true }).click()
  await page.getByRole('textbox', { name: 'name', exact: true }).fill('  Ada  ')
  await page.getByRole('button', { name: '运行样例', exact: true }).click()
  await expect(page.getByRole('heading', { name: /试跑成功/ })).toBeVisible()
  await expect(page.getByLabel('流程输出结果')).toContainText('"name": "Ada"')

  // Create the role, navigation entry and user through the real management forms.
  await page.goto('/system/roles')
  await page.getByRole('button', { name: '新增角色', exact: true }).click()
  await page.getByLabel('角色名称', { exact: true }).fill('验收只读角色')
  await page.getByLabel('角色编码', { exact: true }).fill('E2E_READER')
  const readPermission = page.getByRole('treeitem').filter({ has: page.getByText('查看流程', { exact: true }) }).last()
  await readPermission.locator('.el-checkbox__inner').click()
  await page.getByRole('button', { name: '保存角色', exact: true }).click()
  await expect(page.getByRole('dialog', { name: '新增角色' })).toBeHidden()
  const roles = await readData<{ list: Array<{ id: string; code: string; revision: number; permissions: string[] }> }>(
    await request.get('/api/system/roles', { headers, params: { keyword: 'E2E_READER', size: 20 } })
  )
  const readerRole = roles.list.find(role => role.code === 'E2E_READER')
  expect(readerRole?.permissions).toEqual(['flow:read'])
  if (!readerRole) throw new Error('Reader role was not saved')

  await page.goto('/system/menus')
  const flowMenu = page.getByRole('row').filter({ has: page.getByRole('cell', { name: 'business-flows', exact: true }) })
  await flowMenu.getByRole('button', { name: '编辑', exact: true }).click()
  await page.getByLabel('菜单名称', { exact: true }).fill('业务流程验收')
  await page.getByRole('button', { name: '保存菜单', exact: true }).click()
  await expect(page.getByRole('dialog', { name: '编辑菜单' })).toBeHidden()

  const initialPassword = `Initial-${randomUUID()}`
  const readerPassword = `Reader-${randomUUID()}`
  await page.goto('/system/users')
  await page.getByRole('button', { name: '新增用户', exact: true }).click()
  await page.getByLabel('登录名', { exact: true }).fill('e2e-reader')
  await page.getByLabel('姓名', { exact: true }).fill('验收只读用户')
  await page.getByLabel('初始密码', { exact: true }).fill(initialPassword)
  await page.getByRole('combobox', { name: '角色' }).press('ArrowDown')
  await page.getByRole('option', { name: '验收只读角色', exact: true }).click()
  await page.getByLabel('姓名', { exact: true }).click()
  await page.getByRole('button', { name: '保存用户', exact: true }).click()
  await expect(page.getByRole('dialog', { name: '新增用户' })).toBeHidden()
  await expect(page.getByText('验收只读用户', { exact: true })).toBeVisible()

  await readData(await page.request.post('/api/auth/logout'))
  await page.goto('/login')
  await page.getByLabel('用户名').fill('e2e-reader')
  await page.getByLabel('密码', { exact: true }).fill(initialPassword)
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page).toHaveURL(/\/account\/password$/)
  await page.getByLabel('当前密码', { exact: true }).fill(initialPassword)
  await page.getByLabel('新密码', { exact: true }).fill(readerPassword)
  await page.getByLabel('确认新密码', { exact: true }).fill(readerPassword)
  await page.getByRole('button', { name: '保存密码并重新登录', exact: true }).click()
  await expect(page).toHaveURL(/\/login(?:\?|$)/)
  await page.getByLabel('用户名').fill('e2e-reader')
  await page.getByLabel('密码', { exact: true }).fill(readerPassword)
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page).not.toHaveURL(/\/login(?:\?|$)/)
  await page.goto('/engine/flows')
  await expect(page.getByRole('menuitem', { name: '业务流程验收', exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: '新建流程', exact: true })).toHaveCount(0)
  expect((await page.request.get('/api/system/users')).status()).toBe(403)
  await page.goto('/system/users')
  await expect(page).toHaveURL(/\/forbidden$/)

  // Logging out the administrator revoked all of that account's earlier tokens.
  const freshAdministrator = await readData<{ token: string }>(await request.post('/api/auth/login?client=api', {
    data: { username: 'e2e-admin', password }
  }))
  await readData(await request.put(`/api/system/roles/${readerRole.id}`, {
    headers: { Authorization: `Bearer ${freshAdministrator.token}` },
    data: { code: 'E2E_READER', name: '验收只读角色', description: '', enabled: true,
      permissions: [], revision: readerRole.revision }
  }))
  expect((await page.request.get('/api/engine/flows')).status()).toBe(403)
  await page.goto('/engine/flows')
  await expect(page).toHaveURL(/\/forbidden$/)
  await expect(page.getByRole('menuitem', { name: '业务流程验收', exact: true })).toHaveCount(0)

  // Tenant administration uses the real forms and server checks in the same fresh database.
  await readData(await page.request.post('/api/auth/logout'))
  await page.goto('/login')
  await page.getByLabel('用户名').fill('e2e-admin')
  await page.getByLabel('密码', { exact: true }).fill(password)
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page).not.toHaveURL(/\/login(?:\?|$)/)
  await page.goto('/system/tenants')
  await page.getByRole('button', { name: '新增租户', exact: true }).click()
  await page.getByLabel('租户名称', { exact: true }).fill('租户甲')
  await page.getByLabel('租户编码', { exact: true }).fill('E2E_TENANT_A')
  await page.getByRole('button', { name: '保存租户', exact: true }).click()
  await expect(page.getByRole('dialog', { name: '新增租户' })).toBeHidden()
  const assignedFlow = await readData<string>(await page.request.post('/api/engine/flows', {
    data: { name: '租户归属验收', document: flowDocument }
  }))
  await page.getByRole('textbox', { name: '搜索数据', exact: true }).fill('租户归属验收')
  await page.getByRole('button', { name: '查询', exact: true }).click()
  const resourceRow = page.getByRole('row').filter({ has: page.getByRole('cell', { name: '租户归属验收', exact: true }) })
  await resourceRow.getByRole('button', { name: '更改租户', exact: true }).click()
  await page.getByRole('combobox', { name: '目标租户', exact: true }).press('ArrowDown')
  await page.getByRole('option', { name: '租户甲', exact: true }).click()
  await page.getByRole('button', { name: '确认更改', exact: true }).click()
  await expect(page.getByRole('dialog', { name: '更改数据所属租户' })).toBeHidden()
  await expect(resourceRow.getByRole('cell', { name: '租户甲', exact: true })).toBeVisible()
  const tenantRow = page.getByRole('row').filter({ has: page.getByRole('cell', { name: 'E2E_TENANT_A', exact: true }) })
  await tenantRow.getByRole('button', { name: '管理用户', exact: true }).click()
  await expect(page).toHaveURL(/\/system\/users\?tenantId=/)
  const tenantId = new URL(page.url()).searchParams.get('tenantId')
  if (!tenantId) throw new Error('Tenant user link is missing its tenant')
  await page.getByRole('button', { name: '新增用户', exact: true }).click()
  await page.getByLabel('登录名', { exact: true }).fill('e2e-tenant-admin')
  await page.getByLabel('姓名', { exact: true }).fill('租户甲管理员')
  const tenantInitial = `Initial-${randomUUID()}`, tenantPassword = `Tenant-${randomUUID()}`
  await page.getByLabel('初始密码', { exact: true }).fill(tenantInitial)
  await page.getByRole('combobox', { name: '角色', exact: true }).press('ArrowDown')
  await page.getByRole('option', { name: '租户管理员', exact: true }).click()
  await page.getByLabel('姓名', { exact: true }).click()
  await page.getByRole('button', { name: '保存用户', exact: true }).click()
  await expect(page.getByRole('dialog', { name: '新增用户' })).toBeHidden()
  await readData(await page.request.post('/api/auth/logout'))
  await page.goto('/login')
  await page.getByLabel('用户名').fill('e2e-tenant-admin')
  await page.getByLabel('密码', { exact: true }).fill(tenantInitial)
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page).toHaveURL(/\/account\/password$/)
  await page.getByLabel('当前密码', { exact: true }).fill(tenantInitial)
  await page.getByLabel('新密码', { exact: true }).fill(tenantPassword)
  await page.getByLabel('确认新密码', { exact: true }).fill(tenantPassword)
  await page.getByRole('button', { name: '保存密码并重新登录', exact: true }).click()
  await expect(page).toHaveURL(/\/login(?:\?|$)/)
  await page.getByLabel('用户名').fill('e2e-tenant-admin')
  await page.getByLabel('密码', { exact: true }).fill(tenantPassword)
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page).not.toHaveURL(/\/login(?:\?|$)/)
  const tenantSession = await readData<{ tenantId: string; tenantAdmin: boolean; superAdmin: boolean }>(await page.request.get('/api/auth/me'))
  expect(tenantSession).toMatchObject({ tenantId, tenantAdmin: true, superAdmin: false })
  await readData(await page.request.get(`/api/engine/flows/${assignedFlow}`))
  const tenantRoles = await readData<{ list: Array<{ id: string; code: string }> }>(await page.request.get('/api/system/roles', { params: { keyword: 'VIEWER', size: 20 } }))
  const tenantViewer = tenantRoles.list.find(role => role.code === 'VIEWER')
  if (!tenantViewer) throw new Error('Tenant viewer role was not created')
  expect((await page.request.post('/api/system/users', { data: {
    username: 'forged-tenant-user', displayName: '越权用户', password: `Forged-${randomUUID()}`,
    enabled: true, roleIds: [tenantViewer.id], tenantId: '1'
  } })).status()).toBe(403)
  expect((await page.request.get(`/api/engine/flows/${id}`)).status()).toBe(403)
  expect((await page.request.put(`/api/system/tenants/resources/FLOW/${id}`, { data: { tenantId, expectedTenantId: '1' } })).status()).toBe(403)
  await page.goto('/system/users')
  await expect(page.getByRole('main').getByText('租户甲管理员', { exact: true })).toBeVisible()
  await expect(page.getByRole('main').getByText('e2e-admin', { exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: '新增用户', exact: true }).click()
  await expect(page.getByRole('combobox', { name: '所属租户', exact: true })).toHaveCount(0)
  await page.getByLabel('登录名', { exact: true }).fill('e2e-tenant-member')
  await page.getByLabel('姓名', { exact: true }).fill('租户甲成员')
  await page.getByLabel('初始密码', { exact: true }).fill(`Member-${randomUUID()}`)
  await page.getByRole('combobox', { name: '角色', exact: true }).press('ArrowDown')
  await page.getByRole('option', { name: '只读查看者', exact: true }).click()
  await page.getByLabel('姓名', { exact: true }).click()
  await page.getByRole('button', { name: '保存用户', exact: true }).click()
  await expect(page.getByRole('dialog', { name: '新增用户' })).toBeHidden()
  const tenantUsers = await readData<{ total: number; list: Array<{ tenantId: string }> }>(await page.request.get('/api/system/users'))
  expect(tenantUsers.total).toBe(2)
  expect(tenantUsers.list.every(row => row.tenantId === tenantId)).toBe(true)
  await page.goto('/engine/interaction-config')
  await expect(page.getByRole('tab', { name: '我方全局密钥', exact: true })).toHaveCount(0)
  expect((await page.request.get('/api/engine/interaction-config/keys/global')).status()).toBe(403)
  await page.goto('/system/tenants')
  await expect(page).toHaveURL(/\/forbidden$/)

})


test('real backend: JSON loops call registered actions and published scripts', async ({ page, request }) => {
  test.setTimeout(90_000)
  const { token } = await readData<{ token: string }>(await request.post('/api/auth/login?client=api', { data: { username: 'e2e-admin', password: 'E2eStrongPass-2026!' } }))
  const headers = { Authorization: `Bearer ${token}` }
  await expect.poll(async () => {
    const subjects = await readData<{ code: string; actions: { code: string }[] }[]>(await request.get('/api/engine/action/subjects', { headers }))
    return subjects.some(s => s.code === 'demo_sms' && s.actions.some(a => a.code === 'send'))
  }, { timeout: 15_000, message: 'demo_sms must register through the real gateway client' }).toBe(true)
  const text = { type: 'string' }, empty = { type: 'object', properties: {} }
  const object = (properties: Record<string, unknown>) => ({ type: 'object', properties, required: Object.keys(properties) })
  const constant = (value: unknown) => ({ kind: 'CONSTANT', value })
  const ref = (nodeId: string, ...path: string[]) => ({ kind: 'NODE', nodeId, path })
  const edge = (source: string, target: string) => ({ id: source + target, source, target, port: 'NEXT' })
  const boundary = (id: string, kind: string, inputs = {}) => ({ id, kind, name: id, x: 280, y: kind === 'START' ? 80 : 430, inputs })
  const item = object({ phone: text })
  const body = { documentVersion: '2.0', inputSchema: empty, outputSchema: item,
    nodes: [boundary('bodyStart', 'START'), { id: 'send', kind: 'ATOMIC', name: '代码注册发送短信', x: 280, y: 240, capability: 'actionTrigger', config: { subjectCode: 'demo_sms', actionCode: 'send', failOnError: true }, inputSchema: object({ phone: text }), outputSchema: object({ result: item }), inputs: { phone: constant('13800000000') } }, boundary('bodyEnd', 'END', { phone: ref('send', 'result', 'phone') })],
    edges: [edge('bodyStart', 'send'), edge('send', 'bodyEnd')] }
  const document = { documentVersion: '2.0', inputSchema: empty, outputSchema: object({ items: { type: 'array', items: item } }),
    nodes: [boundary('start', 'START'), { id: 'repeat', kind: 'FOR', name: '次数循环', x: 280, y: 240, inputs: {}, loop: { times: constant(2), maxIterations: 3, body } }, boundary('end', 'END', { items: ref('repeat', 'items') })], edges: [edge('start', 'repeat'), edge('repeat', 'end')] }
  const componentId = await readData<string>(await request.post('/api/engine/business-components', { headers, data: { code: 'json_action_loop', name: 'JSON 动作循环验收', description: '', category: '', document } }))
  const draft = await readData<{ revision: number; draft: { document: unknown } }>(await request.get(`/api/engine/business-components/${componentId}/authoring`, { headers }))
  expect(draft.draft.document).toMatchObject({ documentVersion: '2.0' })
  const validation = await readData<{ success: boolean; compiledHash: string; diagnostics: unknown[] }>(await request.post(`/api/engine/business-components/${componentId}/rules/validate`, { headers, data: { revision: draft.revision } }))
  expect(validation.success, JSON.stringify(validation.diagnostics)).toBe(true)
  await readData(await request.post(`/api/engine/business-components/${componentId}/publish`, { headers, data: { revision: draft.revision, implementationHash: validation.compiledHash } }))
  const result = await readData<{ success: boolean; output: unknown; message: string }>(await request.post(`/api/engine/business-components/${componentId}/versions/1/execute`, { headers, data: { input: {} } }))
  expect(result.success, JSON.stringify(result)).toBe(true); expect(result.output).toEqual({ items: [{ phone: '13800000000' }, { phone: '13800000000' }] })

  const script = await readData<{ id: string; draftVersionNo: number; sourceHash: string }>(await request.post('/api/engine/script/authoring', { headers, data: { scriptCode: 'json_script_echo', scriptName: 'JSON 脚本验收', language: 'groovy', scriptData: 'return "SCRIPT_OK"', enable: 1 } }))
  const scriptVersion = { id: script.id, versionNo: script.draftVersionNo, sourceHash: script.sourceHash }
  await readData(await request.post(`/api/engine/script/${script.id}/validate`, { headers, data: scriptVersion }))
  await readData(await request.post(`/api/engine/script/${script.id}/publish`, { headers, data: scriptVersion }))
  const scriptDocument = { documentVersion: '2.0', inputSchema: empty, outputSchema: object({ value: text }), nodes: [boundary('scriptStart', 'START'), { id: 'script', name: '已发布脚本', kind: 'SCRIPT', x: 280, y: 240, script: { code: 'json_script_echo', version: '1', language: 'groovy' }, inputs: {}, inputSchema: empty, outputSchema: object({ result: text }) }, boundary('scriptEnd', 'END', { value: ref('script', 'result') })], edges: [edge('scriptStart', 'script'), edge('script', 'scriptEnd')] }
  const scriptComponent = await readData<string>(await request.post('/api/engine/business-components', { headers, data: { code: 'json_script_component', name: 'JSON 脚本组件', description: '', category: '', document: scriptDocument } }))
  const scriptValidation = await readData<{ success: boolean; compiledHash: string; diagnostics: unknown[] }>(await request.post(`/api/engine/business-components/${scriptComponent}/rules/validate`, { headers, data: { revision: 1 } }))
  expect(scriptValidation.success, JSON.stringify(scriptValidation.diagnostics)).toBe(true)
  await readData(await request.post(`/api/engine/business-components/${scriptComponent}/publish`, { headers, data: { revision: 1, implementationHash: scriptValidation.compiledHash } }))
  const scriptResult = await readData<{ success: boolean; output: unknown; message: string }>(await request.post(`/api/engine/business-components/${scriptComponent}/versions/1/execute`, { headers, data: { input: {} } }))
  expect(scriptResult.success, JSON.stringify(scriptResult)).toBe(true); expect(scriptResult.output).toEqual({ value: 'SCRIPT_OK' })

  await page.goto('/login'); await page.getByLabel('用户名').fill('e2e-admin'); await page.getByLabel('密码', { exact: true }).fill('E2eStrongPass-2026!'); await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page).not.toHaveURL(/\/login/)
  await page.goto('/engine/components'); await page.getByRole('tab', { name: '组件开发' }).click()
  await page.getByRole('row').filter({ hasText: 'JSON 动作循环验收' }).getByRole('button', { name: '编排规则' }).click()
  await expect(page.getByRole('button', { name: 'HTTP请求', exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '演示短信网关', exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: 'JSON 脚本验收', exact: true })).toBeVisible()
  await page.locator('.node-list').getByRole('button', { name: '次数循环（repeat）', exact: true }).click()
  await page.getByRole('button', { name: '进入循环体', exact: true }).click()
  await page.locator('.node-list').getByRole('button', { name: /代码注册发送短信/ }).click()
  const action = page.getByRole('combobox', { name: '触发动作', exact: true })
  await expect(page.locator('.el-select').filter({ has: action })).toContainText('发送短信')
  await action.press('ArrowDown')
  await expect(page.getByRole('option', { name: '发送短信', exact: true })).toBeVisible()
  await expect(page.getByRole('option', { name: '查询短信状态', exact: true })).toBeVisible()
  await action.press('Escape')
  await page.getByRole('navigation', { name: '画布层级' }).getByRole('button', { name: '组件画布', exact: true }).click()
  await page.getByRole('button', { name: '更多操作', exact: true }).click()
  await page.getByRole('menuitem', { name: 'JSON 协议', exact: true }).click()
  const jsonEditor = page.getByRole('textbox', { name: '规则 JSON' })
  const roundTrip = JSON.parse(await jsonEditor.inputValue()); expect(roundTrip.documentVersion).toBe('2.0')
  await page.getByRole('button', { name: '应用 JSON 到画布' }).click()
  await expect(page.getByRole('dialog', { name: 'JSON 通信协议 · 2.0' })).not.toBeVisible()
})
