/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { test, expect, type Page } from '@playwright/test'
import { mockAdministratorSession } from './helpers/auth-session'
import type { FlowDraft, BusinessFlowDocument, FlowValidation } from '../src/types/engine/business-flow'
import type { BusinessComponent } from '../src/api/engine/business-component'
import type { ExtractionRequest, FlowDeployment, FlowDeploymentHistory } from '../src/api/engine/business-flow'
import type { OperationContract } from '../src/api/engine/data-access'

async function setup(page: Page, editable = true) {
  const operation: OperationContract = { id: '81', code: 'customerData', name: '客户数据', description: '获取客户姓名', type: 'STATIC', version: 2, definitionHash: 'c'.repeat(64), inputSchema: { type: 'object', properties: {} }, outputSchema: { type: 'object', properties: { data: { type: 'object', properties: { name: { type: 'string' } } } } }, permissions: ['datasource:read', 'datasource:use'] }
  const dataOperations = { list: [operation], unavailable: false }
  const session = mockAdministratorSession()
  session.superAdmin = editable; session.permissions = editable ? [] : ['flow:read']
  session.menus = [{ id: '104', parentId: null, code: 'business-flows', name: '业务流程', type: 'PAGE', componentKey: 'EngineFlows', permission: 'flow:read', icon: '', order: 1, visible: true, enabled: true, revision: 1, children: [] }]
  const doc: BusinessFlowDocument = { documentVersion: '2.0', inputSchema: { type: 'object', properties: { name: { type: 'string', title: '客户姓名' } }, required: ['name'] }, outputSchema: { type: 'object', properties: {} },
    nodes: [{ id: 'start', name: '流程输入', kind: 'START', x: 240, y: 80, inputs: {} }, { id: 'end', name: '流程输出', kind: 'END', x: 240, y: 280, inputs: {} }], edges: [{ id: 'edge', source: 'start', target: 'end', port: 'NEXT' }] }
  const state = { draft: { id: '61', code: 'flow_61', name: '客户问候', revision: 1, publishedVersion: null, documentHash: 'a'.repeat(64), document: doc, diagnostics: [], validation: null, permissions: editable ? ['flow:read', 'flow:edit', 'flow:validate', 'flow:publish', 'flow:debug'] : ['flow:read'] } as FlowDraft, saved: 0, published: false, conflict: false, previews: [] as { revision: number; documentHash: string; input: Record<string, unknown>; mocks: Record<string, unknown> }[], components: [] as BusinessComponent[], extractions: [] as ExtractionRequest[], cases: [] as { id: string; name: string; revision: number; expected: Record<string, unknown> }[], regressionRuns: 0, deployments: [] as FlowDeployment[], deploymentHistory: [] as FlowDeploymentHistory[], rollbackRequests: [] as { environmentCode: string; historyId: string; expectedTargetRevision: number }[] }
  await page.route(url => url.pathname.startsWith('/api/'), route => {
    const path = new URL(route.request().url()).pathname, method = route.request().method()
    const reply = (data: unknown) => route.fulfill({ json: { code: 200, msg: 'ok', data } })
    if (path === '/api/auth/status') return reply({ initialized: true, authenticated: true })
    if (path === '/api/auth/me') return reply(session)
    if (path === '/api/auth/refresh') return reply(null)
    if (path === '/api/engine/flows') return reply({ list: [state.draft], total: 1, current: 1, size: 20, pages: 1 })
    if (path === '/api/engine/flows/61/deployments' && method === 'GET') return reply(state.deployments)
    if (path === '/api/engine/flows/61/deployments/history' && method === 'GET') {
      const environment = new URL(route.request().url()).searchParams.get('environment')
      return reply(state.deploymentHistory.filter(row => row.environmentCode === environment))
    }
    if (path === '/api/engine/flows/61/deployments/rollback' && method === 'POST') {
      const request = route.request().postDataJSON() as { environmentCode: string; historyId: string; expectedTargetRevision: number }
      state.rollbackRequests.push(request)
      const target = state.deploymentHistory.find(row => row.id === request.historyId && row.environmentCode === request.environmentCode)
      const current = state.deployments.find(row => row.code === request.environmentCode)
      if (target && current) {
        const previousVersion = current.version
        current.version = target.version; current.hash = target.compiledHash; current.revision++
        state.deploymentHistory.unshift({ ...target, id: 'rollback-1', previousVersion, deployedBy: '管理员', deployedAt: '2026-12-10 12:30:00' })
      }
      return reply(null)
    }
    if (path === '/api/engine/business-components') {
      const url = new URL(route.request().url()), keyword = (url.searchParams.get('keyword') || '').toLowerCase(), current = Number(url.searchParams.get('current') || 1)
      const latest = [...new Map(state.components.map(c => [c.code, c])).values()].filter(c => `${c.name} ${c.code}`.toLowerCase().includes(keyword))
      return reply({ list: latest.slice((current - 1) * 30, current * 30), total: latest.length, current, size: 30, pages: Math.ceil(latest.length / 30) })
    }
    if (path.startsWith('/api/engine/business-components/contracts/')) return reply(state.components.find(c => c.code === path.split('/').at(-2) && c.version === Number(path.split('/').at(-1))))
    if (/^\/api\/engine\/business-components\/[^/]+\/versions$/.test(path)) return reply(state.components.filter(c => c.id === path.split('/').at(-2)))
    if (path === '/api/engine/data-operations') {
      if (dataOperations.unavailable) return route.fulfill({ status: 503, json: { code: 503, msg: '数据操作暂不可用' } })
      const url = new URL(route.request().url()), keyword = (url.searchParams.get('keyword') || '').toLowerCase(), current = Number(url.searchParams.get('current') || 1)
      const matches = dataOperations.list.filter(o => o.name.toLowerCase().includes(keyword) || o.code.toLowerCase().includes(keyword))
      return reply({ list: matches.slice((current - 1) * 30, current * 30), total: matches.length, current, size: 30, pages: Math.ceil(matches.length / 30) })
    }
    if (path === '/api/engine/data-operations/81/versions') return reply([{ ...operation, version: 1 }, operation])
    if (path.startsWith('/api/engine/data-operations/contracts/customerData/')) return reply({ ...operation, version: Number(path.split('/').at(-1)) })
    if (path === '/api/engine/flows/61' && method === 'GET') return reply(state.draft)
    if (path === '/api/engine/flows/61' && method === 'PUT') {
      if (state.conflict) return route.fulfill({ status: 409, json: { code: 409, msg: '流程已修改，请刷新并重新校验后重试' } })
      const body = route.request().postDataJSON() as { name: string; revision: number; document: BusinessFlowDocument }
      state.draft = { ...state.draft, name: body.name, document: body.document, revision: body.revision + 1, validation: null }; state.saved++
      return reply(state.draft.revision)
    }
    if (path === '/api/engine/flows/61/validate') {
      const result: FlowValidation = { revision: state.draft.revision, documentHash: state.draft.documentHash, version: 1, compiledHash: 'b'.repeat(64), success: true, diagnostics: [] }
      state.draft.validation = result; return reply(result)
    }
    if (path === '/api/engine/flows/61/publish') { state.published = true; state.draft.publishedVersion = 1; return reply(null) }
    if (path === '/api/engine/flows/61/versions') return reply([])
    if (path === '/api/engine/flows/61/test-cases' && method === 'POST') { const data = route.request().postDataJSON(); state.cases.push({ id: '101', name: data.name, revision: 1, expected: data.expected }); return reply('101') }
    if (path === '/api/engine/flows/61/test-cases') return reply(state.cases)
    if (path === '/api/engine/flows/61/test-cases/run') { state.regressionRuns++; return reply({ success: true, cases: state.cases.map(c => ({ ...c, success: true, message: '公开输出与预期一致' })) }) }
    if (path === '/api/engine/flows/61/test-cases/101' && method === 'DELETE') { state.cases = []; return reply(null) }

    if (path === '/api/engine/flows/61/preview') { state.previews.push(route.request().postDataJSON()); return reply({ executionId: 'preview-1', success: true, durationMs: 3, output: { name: 'ADA' }, diagnostics: [], nodeStates: { start: 'SUCCEEDED', end: 'SUCCEEDED' } }) }
    if (path === '/api/engine/flows/61/extraction/check') {
      const request = route.request().postDataJSON() as ExtractionRequest
      return reply({ nodeCount: 1, inputs: [{ key: 'in1', name: request.inputNames.in1 || 'name', label: '流程输入 / 客户姓名', schema: { type: 'string' }, required: true, source: { kind: 'INPUT', path: ['name'] } }], outputs: [{ key: 'out1', name: request.outputNames.out1 || 'name', label: '清洗姓名 / name', schema: { type: 'string' }, required: true, source: { kind: 'NODE', nodeId: 'clean', path: ['name'] } }] })
    }
    if (path === '/api/engine/flows/61/extraction') {
      const request = route.request().postDataJSON() as ExtractionRequest; state.extractions.push(request)
      const inputName = request.inputNames.in1!, outputName = request.outputNames.out1!
      const component: BusinessComponent = { id: '92', code: request.code, name: request.name, description: request.description, category: request.category, version: 1, inputSchema: { type: 'object', properties: { [inputName]: { type: 'string' } }, required: [inputName] }, outputSchema: { type: 'object', properties: { [outputName]: { type: 'string' } }, required: [outputName] }, permissions: ['component:read', 'component:use'] }
      state.components = [component, { ...component, version: 2 }]
      state.draft.document.nodes = state.draft.document.nodes.map(n => n.id === 'clean' ? { id: 'call', kind: 'COMPONENT', name: request.name, x: n.x, y: n.y, inputs: { [inputName]: { kind: 'INPUT', path: ['name'] } }, componentCode: request.code, componentVersion: 1 } : n.kind === 'END' ? { ...n, inputs: { name: { kind: 'NODE', nodeId: 'call', path: [outputName] } } } : n)
      state.draft.document.edges = state.draft.document.edges.map(e => ({ ...e, source: e.source === 'clean' ? 'call' : e.source, target: e.target === 'clean' ? 'call' : e.target }))
      state.draft.revision++; state.draft.validation = null
      return reply({ componentId: '92', version: 1, revision: state.draft.revision, callNodeId: 'call' })
    }
    return route.fulfill({ status: 404, json: { code: 404, msg: '未定义的测试请求' } })
  })
  return Object.assign(state, { dataOperations })
}

test('deployment history rolls production back to a prior version', async ({ page }) => {
  const state = await setup(page)
  state.deployments = [
    { code: 'DEV', name: '开发', sequence: 1, version: 3, hash: 'a'.repeat(64), packageHash: 'c'.repeat(64), revision: 5 },
    { code: 'TEST', name: '测试', sequence: 2, version: 3, hash: 'a'.repeat(64), packageHash: 'c'.repeat(64), revision: 4 },
    { code: 'PROD', name: '生产', sequence: 3, version: 3, hash: 'a'.repeat(64), packageHash: 'c'.repeat(64), revision: 7 }
  ]
  state.deploymentHistory = [
    { id: 'prod-v3', environmentCode: 'PROD', version: 3, compiledHash: 'a'.repeat(64), packageHash: 'c'.repeat(64), previousVersion: 2, deployedBy: '李四', deployedAt: '2026-12-10 10:00:00' },
    { id: 'prod-v2', environmentCode: 'PROD', version: 2, compiledHash: 'b'.repeat(64), packageHash: 'd'.repeat(64), previousVersion: 1, deployedBy: '张三', deployedAt: '2026-12-09 10:00:00' }
  ]

  await page.goto('/engine/flows')
  await page.getByRole('button', { name: '环境晋级', exact: true }).click()
  const deploymentDialog = page.getByRole('dialog', { name: '环境晋级' })
  const productionRow = deploymentDialog.locator('tr').filter({ hasText: /^生产/ })
  await productionRow.getByRole('button', { name: '历史', exact: true }).click()

  const historyDialog = page.getByRole('dialog', { name: '生产部署历史' })
  await expect(historyDialog.getByText('2026-12-09 10:00:00', { exact: true })).toBeVisible()
  await historyDialog.getByRole('button', { name: '回滚到此版本', exact: true }).click()
  const confirmation = page.getByRole('dialog', { name: '确认环境回滚' })
  await expect(confirmation).toContainText('将生产当前版本 v3切回历史版本 v2')
  await confirmation.getByRole('button', { name: '回滚版本', exact: true }).click()

  await expect.poll(() => state.rollbackRequests).toEqual([{ environmentCode: 'PROD', historyId: 'prod-v2', expectedTargetRevision: 7 }])
  await expect.poll(() => state.deployments.find(row => row.code === 'PROD')?.version).toBe(2)
  await historyDialog.getByRole('button', { name: '关闭', exact: true }).click()
  await expect(productionRow).toContainText('v2')
})

test('mobile flow editor keeps the canvas usable and preserves edits across panel changes', async ({ page }, info) => {
  test.skip(info.project.name !== 'mobile-chromium')
  const state = await setup(page)
  await page.setViewportSize({ width: 320, height: 700 })
  await page.goto('/engine/flows')
  await page.getByRole('button', { name: '打开画布', exact: true }).click()
  const canvas = page.locator('.graph-area')
  await expect.poll(async () => (await canvas.boundingBox())?.width ?? 0).toBeGreaterThanOrEqual(290)
  await page.getByRole('button', { name: '字段映射', exact: true }).click()
  await page.getByRole('textbox', { name: '步骤名称' }).fill('手机编辑步骤')
  await page.getByRole('textbox', { name: '步骤名称' }).press('Tab')
  await page.getByRole('button', { name: '收起节点面板', exact: true }).click()
  await expect(page.getByRole('complementary', { name: '流程节点' })).toBeHidden()
  await page.getByRole('button', { name: '展开节点面板', exact: true }).click()
  await expect(page.getByRole('textbox', { name: '步骤名称' })).toHaveValue('手机编辑步骤')
  await page.getByRole('button', { name: '保存草稿', exact: true }).click()
  await expect.poll(() => state.draft.document.nodes.some(node => node.name === '手机编辑步骤')).toBe(true)

  for (const width of [320, 390, 768, 1440]) {
    await page.setViewportSize({ width, height: 844 })
    await expect.poll(() => page.locator('.app-main').evaluate(element => element.scrollWidth <= element.clientWidth)).toBe(true)
    if (width < 768) {
      await expect.poll(async () => (await canvas.boundingBox())?.width ?? 0).toBeGreaterThanOrEqual(width - 30)
      const sizes = await page.locator('.canvas-tools .el-button').evaluateAll(buttons => buttons.map(button => button.getBoundingClientRect().height))
      expect(Math.min(...sizes)).toBeGreaterThanOrEqual(44)
    }
  }
})

test('business author configures typed fields, saves, validates and publishes', async ({ page }) => {
  const state = await setup(page)
  const errors: string[] = []; page.on('pageerror', e => errors.push(e.message))
  await page.goto('/engine/flows')
  await page.getByRole('button', { name: '打开画布', exact: true }).click()
  await expect(page.getByRole('heading', { name: '客户问候' })).toBeVisible()
  await page.getByRole('button', { name: '编辑信息', exact: true }).click()
  const information = page.getByRole('dialog', { name: '编辑流程信息' })
  await information.getByRole('textbox', { name: '流程名称' }).fill('客户问候流程')
  await information.getByRole('button', { name: '确定', exact: true }).click()
  await expect(page.getByRole('heading', { name: '客户问候流程' })).toBeVisible()
  await page.getByRole('navigation', { name: '节点列表', exact: true }).getByRole('button', { name: /^流程输出（/ }).click()
  await page.getByRole('textbox', { name: '流程输出新字段名' }).fill('name')
  await page.getByRole('button', { name: '添加字段', exact: true }).click()
  await page.getByRole('combobox', { name: 'name来源方式' }).press('ArrowDown')
  await page.getByRole('option', { name: '引用字段', exact: true }).click()
  await page.getByRole('combobox', { name: 'name来源字段' }).press('ArrowDown')
  await page.getByRole('option', { name: '流程输入 / 客户姓名（文本）', exact: true }).click()
  await expect(page.getByRole('button', { name: '发布流程', exact: true })).toBeDisabled()
  await page.getByRole('button', { name: '保存草稿', exact: true }).click()
  await expect.poll(() => state.saved).toBe(1)
  expect(state.draft.name).toBe('客户问候流程')
  expect(state.draft.document.nodes.find(n => n.kind === 'END')?.inputs.name).toEqual({ kind: 'INPUT', path: ['name'] })
  await page.getByRole('button', { name: '校验流程', exact: true }).click()
  await expect(page.getByText('校验通过，可发布当前已保存的流程。')).toBeVisible()
  await page.getByRole('button', { name: '发布流程', exact: true }).click()
  await expect.poll(() => state.published).toBe(true)
  await expect(page.getByText('草稿已保存 · 已发布 v1')).toBeVisible()
  expect(errors).toEqual([])
})

test('keeps local changes on a save conflict and supports undo', async ({ page }) => {
  const state = await setup(page); state.conflict = true
  await page.goto('/engine/flows'); await page.getByRole('button', { name: '打开画布' }).click()
  await page.getByRole('button', { name: '字段映射', exact: true }).click()
  await expect(page.getByText('有未保存修改')).toBeVisible()
  await page.getByRole('button', { name: '保存草稿' }).click()
  await expect(page.getByRole('alert').filter({ hasText: '流程已修改' }).first()).toBeVisible()
  await expect(page.getByRole('textbox', { name: '步骤名称' })).toHaveValue('字段映射')
  await page.getByRole('button', { name: '撤销', exact: true }).click()
  await expect(page.getByText('草稿已保存', { exact: true })).toBeVisible()
})

test('canvas deletes selected edges and nodes by keyboard with undo and protects text and boundaries', async ({ page }) => {
  const state = await setup(page)
  await page.goto('/engine/flows'); await page.getByRole('button', { name: '打开画布' }).click()
  await page.locator('.lf-edge').click()
  await expect(page.getByRole('complementary', { name: '节点信息' })).toHaveCount(0)
  await page.keyboard.press('Delete')
  await expect(page.locator('.lf-edge')).toHaveCount(0)
  await expect(page.locator('[data-node-id]')).toHaveCount(2)
  await page.getByRole('button', { name: '撤销', exact: true }).click()
  await expect(page.locator('.lf-edge')).toHaveCount(1)
  for (const [id, key] of [['start', 'Delete'], ['end', 'Backspace']]) {
    await page.locator(`[data-node-id="${id}"]`).click(); await page.keyboard.press(key!)
    await expect(page.locator('[data-node-id]')).toHaveCount(2)
  }
  await page.getByRole('button', { name: '字段映射', exact: true }).click()
  const field = page.getByRole('textbox', { name: '步骤名称' })
  await field.fill('AB'); await field.press('End'); await field.press('Backspace')
  await expect(field).toHaveValue('A'); await field.press('Home'); await field.press('Delete')
  await expect(field).toHaveValue(''); await expect(page.locator('[data-node-id]')).toHaveCount(3)
  await field.fill('删除测试'); await field.press('Tab')
  await page.getByRole('button', { name: '适应画布', exact: true }).click()
  await page.getByRole('button', { name: '画布节点：删除测试', exact: true }).click(); await page.keyboard.press('Backspace')
  await expect(page.locator('[data-node-id]')).toHaveCount(2)
  await page.getByRole('button', { name: '撤销', exact: true }).click()
  await expect(page.getByRole('button', { name: '画布节点：删除测试', exact: true })).toBeVisible()
  await page.getByRole('button', { name: '画布节点：删除测试', exact: true }).click(); await page.keyboard.press('Delete')
  await page.getByRole('button', { name: '保存草稿', exact: true }).click()
  await expect.poll(() => state.saved).toBe(1)
  expect(state.draft.document.nodes.map(n => n.kind)).toEqual(['START', 'END'])
  expect(state.draft.document.edges).toHaveLength(1)
})

for (const editable of [true, false]) test(`canvas keyboard activates focused nodes in ${editable ? 'editable' : 'readonly'} mode`, async ({ page }) => {
  await setup(page, editable)
  await page.goto('/engine/flows'); await page.getByRole('button', { name: '打开画布' }).click()
  const start = page.getByRole('button', { name: '画布节点：流程输入', exact: true })
  const end = page.getByRole('button', { name: '画布节点：流程输出', exact: true })
  const name = page.getByRole('textbox', { name: '步骤名称' })
  await start.click()
  await start.focus(); await page.keyboard.press('Tab')
  await expect(end).toBeFocused()
  await page.keyboard.press('Enter')
  await expect(name).toHaveValue('流程输出')
  await expect(end).toBeFocused()
  await page.keyboard.press('Shift+Tab')
  await expect(start).toBeFocused()
  await page.keyboard.press('Space')
  await expect(name).toHaveValue('流程输入')
  await expect(start).toBeFocused()
  if (!editable) {
    await page.keyboard.press('Delete')
    await expect(page.locator('[data-node-id]')).toHaveCount(2)
  }
})

test('reader can inspect the graph but has no authoring or publication controls', async ({ page }) => {
  const state = await setup(page, false)
  state.draft.document.nodes.push({ id: 'map', name: '只读映射', kind: 'MAP', x: 440, y: 180, inputs: {}, outputSchema: { type: 'object', properties: {} } })
  await page.goto('/engine/flows'); await page.getByRole('button', { name: '打开画布' }).click()
  await expect(page.getByRole('heading', { name: '客户问候' })).toBeVisible()
  await expect(page.getByRole('button', { name: '保存草稿' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '发布流程' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '样例试跑', exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '字段映射', exact: true })).toBeDisabled()
  await expect(page.getByRole('button', { name: '编辑信息', exact: true })).toHaveCount(0)
  await expect(page.getByRole('complementary', { name: '节点信息' })).toHaveCount(0)
  await page.getByRole('navigation', { name: '节点列表', exact: true }).getByRole('button', { name: /^流程输入（/ }).click()
  await expect(page.getByRole('textbox', { name: '步骤名称' })).toBeDisabled()
  await page.locator('[data-node-id="map"]').click()
  await page.keyboard.press('Delete'); await page.keyboard.press('Backspace')
  await expect(page.locator('[data-node-id]')).toHaveCount(3)
  await page.locator('.lf-edge').click(); await page.keyboard.press('Delete')
  await expect(page.locator('.lf-edge')).toHaveCount(1)
})

test('author configures ordered cleaning and runs a typed sample without editing JSON', async ({ page }) => {
  const state = await setup(page)
  await page.goto('/engine/flows'); await page.getByRole('button', { name: '打开画布' }).click()
  await page.getByRole('navigation', { name: '节点列表', exact: true }).getByRole('button', { name: /^流程输出（/ }).click()
  await page.getByRole('textbox', { name: '流程输出新字段名' }).fill('name'); await page.getByRole('button', { name: '添加字段', exact: true }).click()
  await page.getByRole('combobox', { name: 'name来源方式' }).press('ArrowDown'); await page.getByRole('option', { name: '引用字段', exact: true }).click()
  await page.getByRole('combobox', { name: 'name来源字段' }).press('ArrowDown'); await page.getByRole('option', { name: '流程输入 / 客户姓名（文本）', exact: true }).click()
  await page.getByRole('combobox', { name: 'name添加处理' }).press('ArrowDown'); await page.getByRole('option', { name: '去除首尾空白', exact: true }).click()
  await page.getByRole('combobox', { name: 'name添加处理' }).press('ArrowDown'); await page.getByRole('option', { name: '转大写', exact: true }).click()
  await expect(page.getByRole('button', { name: '样例试跑', exact: true })).toBeDisabled()
  await page.getByRole('button', { name: '保存草稿', exact: true }).click(); await expect.poll(() => state.saved).toBe(1)
  expect(state.draft.document.nodes.find(n => n.kind === 'END')!.inputs.name?.steps).toEqual([{ function: 'TRIM', version: 1 }, { function: 'UPPER', version: 1 }])
  await page.getByRole('button', { name: '样例试跑', exact: true }).click()
  const panel = page.getByRole('dialog', { name: '样例试跑' })
  await panel.getByRole('button', { name: '运行样例' }).click(); await expect(panel.getByText('请检查标出的样例字段。')).toBeVisible(); expect(state.previews).toHaveLength(0)
  await panel.getByRole('combobox', { name: '客户姓名的填写方式' }).press('ArrowDown'); await page.getByRole('option', { name: '填写值', exact: true }).click()
  await panel.getByRole('textbox', { name: '客户姓名', exact: true }).fill(' Ada ')
  await panel.getByRole('button', { name: '运行样例' }).click(); await expect.poll(() => state.previews.length).toBe(1)
  expect(state.previews[0]).toEqual({ revision: 2, documentHash: 'a'.repeat(64), input: { name: ' Ada ' }, mocks: {} })
  await expect(panel.getByRole('heading', { name: '试跑成功 · 3 ms' })).toBeVisible(); await expect(panel.getByLabel('流程输出结果')).toContainText('ADA')
  await panel.getByRole('textbox', { name: '回归样例名称' }).fill('姓名标准化')
  await panel.getByRole('button', { name: '保存回归样例' }).click(); await expect.poll(() => state.cases.length).toBe(1)
  expect(state.cases[0]?.expected).toEqual({ name: 'ADA' })
  await panel.press('Escape'); await expect(panel).not.toBeVisible()
  await page.getByRole('button', { name: '回归样例', exact: true }).click()
  const regression = page.getByRole('dialog', { name: '回归样例', exact: true })
  await expect(regression.getByText('姓名标准化', { exact: true })).toBeVisible()
  await regression.getByRole('button', { name: '运行全部样例' }).click(); await expect.poll(() => state.regressionRuns).toBe(1)
  await expect(regression.getByText('公开输出与预期一致')).toBeVisible()
  await expect(regression).toHaveCSS('transform', 'none')
})

test('author uses direct condition destinations and a jump without complex control nodes', async ({ page }) => {
  const state = await setup(page)
  await page.goto('/engine/flows'); await page.getByRole('button', { name: '打开画布' }).click()
  for (const name of ['并行处理', '逐条循环', '错误处理', '列表处理']) await expect(page.getByRole('button', { name, exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: '条件控制', exact: true }).click()
  await expect(page.getByRole('combobox', { name: '满足条件时', exact: true })).toBeVisible()
  await expect(page.getByRole('combobox', { name: '不满足条件时', exact: true })).toBeVisible()
  await page.getByRole('button', { name: '跳转节点', exact: true }).click()
  await page.getByRole('combobox', { name: '跳转目标', exact: true }).press('ArrowDown')
  await page.getByRole('option', { name: '流程输出', exact: true }).click()
  await page.locator('.node-list button').filter({ hasText: '条件控制' }).click()
  await page.getByRole('combobox', { name: '满足条件时', exact: true }).press('ArrowDown'); await page.getByRole('option', { name: '跳转节点', exact: true }).click()
  await expect(page.getByRole('option', { name: '跳转节点', exact: true })).not.toBeVisible()
  await page.getByRole('combobox', { name: '不满足条件时', exact: true }).press('ArrowDown'); await page.locator('.el-select-dropdown:visible').getByRole('option', { name: '流程输出', exact: true }).click()
  await page.getByRole('button', { name: '保存草稿', exact: true }).click(); await expect.poll(() => state.saved).toBe(1)
  expect(state.draft.document.nodes.map(n => n.kind)).toEqual(['START', 'END', 'IF', 'JUMP'])
  const choice = state.draft.document.nodes.find(n => n.kind === 'IF')!, jump = state.draft.document.nodes.find(n => n.kind === 'JUMP')!
  expect(state.draft.document.edges.filter(e => e.source === choice.id)).toEqual(expect.arrayContaining([expect.objectContaining({ port: 'TRUE', target: jump.id }), expect.objectContaining({ port: 'FALSE', target: 'end' })]))
})

test('component picker supports search, cancel, selection, fixed version and one-step undo', async ({ page }) => {
  const state = await setup(page)
  state.components = Array.from({ length: 32 }, (_, i) => ({ id: String(200 + i), code: `customer${i}`, name: `客户处理 ${i}`, description: '标准化客户字段，供业务流程复用。', category: '客户服务', version: 1, inputSchema: { type: 'object', properties: {} }, outputSchema: { type: 'object', properties: {} }, permissions: ['component:use'] }))
  await page.goto('/engine/flows'); await page.getByRole('button', { name: '打开画布' }).click()
  await page.getByRole('button', { name: '业务组件', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '选择业务组件', exact: true })
  await expect(dialog).toBeVisible(); await expect(dialog.getByRole('button', { name: '使用此组件' })).toBeDisabled()
  await expect(dialog.locator('.component-option')).toHaveCount(30)
  await dialog.locator('.btn-next').click(); await expect(dialog.locator('.component-option')).toHaveCount(2)
  await expect(dialog.getByRole('button', { name: /客户处理 31/ })).toBeVisible()
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await expect(page.getByText('草稿已保存', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '业务组件', exact: true }).click()
  await dialog.getByRole('textbox', { name: '搜索业务组件' }).fill('no-match')
  await expect(dialog.getByText('没有找到可使用的组件，请尝试其他关键词。')).toBeVisible()
  await dialog.getByRole('textbox', { name: '搜索业务组件' }).fill('customer31')
  const choice = dialog.getByRole('button', { name: /客户处理 31/ }); await choice.click()
  await expect(dialog.getByRole('button', { name: '使用此组件' })).toBeEnabled()
  await expect(dialog).toHaveCSS('transform', 'none')
  await dialog.getByRole('button', { name: '使用此组件' }).click(); await expect(dialog).not.toBeVisible()
  await expect(page.getByRole('textbox', { name: '步骤名称' })).toHaveValue('客户处理 31')
  await page.getByRole('button', { name: '撤销', exact: true }).click(); await expect(page.getByText('草稿已保存', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '重做', exact: true }).click()
  await page.getByRole('button', { name: '保存草稿', exact: true }).click(); await expect.poll(() => state.saved).toBe(1)
  expect(state.draft.document.nodes.filter(n => n.kind === 'COMPONENT')).toEqual([expect.objectContaining({ name: '客户处理 31', componentCode: 'customer31', componentVersion: 1 })])
})

test('dragging opens a picker, cancel leaves no node, and confirmation uses the drop position', async ({ page }, info) => {
  test.skip(info.project.name !== 'chromium', 'Native mouse drag is exercised on desktop; mobile uses the same click entry.')
  const state = await setup(page); await page.goto('/engine/flows'); await page.getByRole('button', { name: '打开画布' }).click()
  await page.getByRole('button', { name: '业务组件', exact: true }).dragTo(page.locator('.canvas-shell'), { targetPosition: { x: 90, y: 100 } })
  const dialog = page.getByRole('dialog', { name: '选择业务组件', exact: true })
  await expect(dialog).toBeVisible(); await expect(dialog.getByText('暂无可使用的组件，请联系开发人员发布并授权。')).toBeVisible()
  await dialog.press('Escape'); await expect(dialog).not.toBeVisible()
  await expect(page.getByText('草稿已保存', { exact: true })).toBeVisible()
  await expect(page.locator('.node-list .node-row')).toHaveCount(2)
  state.components = [{ id: '92', code: 'normalize', name: '客户标准化', description: '公开的客户处理能力', category: '客户', version: 2, inputSchema: { type: 'object' }, outputSchema: { type: 'object' }, permissions: ['component:use'] }]
  await page.getByRole('button', { name: '业务组件', exact: true }).dragTo(page.locator('.canvas-shell'), { targetPosition: { x: 90, y: 100 } })
  await dialog.getByRole('button', { name: /客户标准化/ }).click(); await dialog.getByRole('button', { name: '使用此组件' }).click(); await expect(dialog).not.toBeVisible()
  const graph = await page.locator('.canvas-shell').boundingBox(), placed = await page.locator('.lf-node').filter({ hasText: '客户标准化' }).boundingBox()
  expect(graph).toBeTruthy(); expect(placed).toBeTruthy()
  expect(Math.abs(placed!.x + placed!.width / 2 - graph!.x - 90)).toBeLessThan(4)
  expect(Math.abs(placed!.y + placed!.height / 2 - graph!.y - 100)).toBeLessThan(4)
  await page.getByRole('button', { name: '保存草稿', exact: true }).click(); await expect.poll(() => state.saved).toBe(1)
  expect(state.draft.document.nodes.filter(n => n.kind === 'COMPONENT')).toHaveLength(1)
})

test('picker retries catalog failure and rejects revoked use before adding a node', async ({ page }) => {
  const state = await setup(page)
  state.components = [{ id: '92', code: 'normalize', name: '客户标准化', description: '', category: '客户', version: 1, inputSchema: { type: 'object' }, outputSchema: { type: 'object' }, permissions: ['component:use'] }]
  let failed = false
  await page.route('**/api/engine/business-components?**', route => {
    if (!failed) { failed = true; return route.fulfill({ status: 503, json: { code: 503, msg: '暂时不可用' } }) }
    return route.fallback()
  })
  await page.route('**/api/engine/business-components/contracts/normalize/1', route => route.fulfill({ status: 403, json: { code: 403, msg: '此组件已不可使用' } }))
  await page.goto('/engine/flows'); await page.getByRole('button', { name: '打开画布' }).click()
  await page.getByRole('button', { name: '业务组件', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '选择业务组件', exact: true })
  await expect(dialog.getByText('组件目录加载失败，请重试。')).toBeVisible()
  await dialog.getByRole('button', { name: '重新加载' }).click()
  await dialog.getByRole('button', { name: /客户标准化/ }).click(); await dialog.getByRole('button', { name: '使用此组件' }).click()
  await expect(dialog.getByRole('alert')).toContainText('此组件已不可使用')
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await expect(page.getByText('草稿已保存', { exact: true })).toBeVisible()
  await expect(page.locator('.node-list .node-row')).toHaveCount(2)
})

test('data operation dropdown opens directly, filters by name or code and loads more choices', async ({ page }) => {
  const state = await setup(page)
  const base = state.dataOperations.list[0]!
  state.dataOperations.list.push(...Array.from({ length: 31 }, (_, i) => ({ ...base, id: `extra-${i}`, code: `archive${i}`, name: `归档数据 ${i}` })))
  await page.goto('/engine/flows'); await page.getByRole('button', { name: '打开画布' }).click()
  await page.getByRole('button', { name: '获取数据', exact: true }).click()
  const field = page.getByRole('combobox', { name: '选择数据操作', exact: true })
  const select = page.locator('.el-select').filter({ has: field })
  await expect(select.locator('.el-select__caret')).toBeVisible()
  await field.click()
  await expect(page.getByRole('option', { name: '客户数据 · STATIC' })).toBeVisible()
  await page.getByRole('button', { name: '加载更多数据操作' }).click()
  const last = page.getByRole('option', { name: '归档数据 30 · STATIC' })
  await last.scrollIntoViewIfNeeded(); await expect(last).toBeVisible()
  await expect(page.getByRole('button', { name: '加载更多数据操作' })).toHaveCount(0)
  await field.fill('customerDa')
  await expect(page.getByRole('option', { name: '客户数据 · STATIC' })).toBeVisible()
  await expect(page.getByRole('option', { name: /归档数据/ })).toHaveCount(0)
  await field.fill('客户')
  await expect(page.getByRole('option', { name: '客户数据 · STATIC' })).toBeVisible()
  await field.fill('不存在')
  await expect(page.getByText('未找到匹配的数据操作', { exact: true })).toBeVisible()
  await field.fill('')
  await expect(page.getByRole('option', { name: '客户数据 · STATIC' })).toBeVisible()
  await field.fill('archive30')
  await expect(last).toBeVisible()
  await field.press('Escape'); await field.press('Escape'); await field.click()
  await expect(page.getByRole('option', { name: '客户数据 · STATIC' })).toBeVisible()
  await field.press('Escape')
  state.dataOperations.unavailable = true
  await field.click()
  await expect(page.getByRole('alert').filter({ hasText: '数据操作加载失败' })).toBeVisible()
  await field.press('Escape'); state.dataOperations.unavailable = false; await field.click()
  await expect(page.getByRole('option', { name: '客户数据 · STATIC' })).toBeVisible()
  await expect(page.getByRole('alert').filter({ hasText: '数据操作加载失败' })).toHaveCount(0)
  await field.press('Escape'); state.dataOperations.list = []; await field.click()
  await expect(page.getByText('暂无已授权的可用数据操作', { exact: true })).toBeVisible()
})

test('author binds a fixed data operation version and selects its public output field', async ({ page }) => {
  const state = await setup(page)
  await page.goto('/engine/flows'); await page.getByRole('button', { name: '打开画布' }).click()
  await page.getByRole('button', { name: '获取数据', exact: true }).click()
  await page.getByRole('combobox', { name: '选择数据操作' }).click(); await page.getByRole('option', { name: '客户数据 · STATIC' }).click()
  await page.getByRole('combobox', { name: '数据操作固定版本' }).press('ArrowDown'); await page.getByRole('option', { name: 'v1', exact: true }).click()
  await page.getByRole('combobox', { name: '下一步', exact: true }).press('ArrowDown'); await page.getByRole('option', { name: '流程输出', exact: true }).click()
  await page.locator('.node-list button').filter({ hasText: '流程输入' }).click()
  await page.getByRole('combobox', { name: '下一步', exact: true }).press('ArrowDown'); await page.getByRole('option', { name: '获取数据', exact: true }).click()
  await page.getByRole('navigation', { name: '节点列表', exact: true }).getByRole('button', { name: /^流程输出（/ }).click()
  await page.getByRole('textbox', { name: '流程输出新字段名' }).fill('name'); await page.getByRole('button', { name: '添加字段', exact: true }).click()
  await page.getByRole('combobox', { name: 'name来源方式' }).press('ArrowDown'); await page.getByRole('option', { name: '引用字段', exact: true }).click()
  await page.getByRole('combobox', { name: 'name来源字段' }).press('ArrowDown'); await page.getByRole('option', { name: '获取数据 / data / name（文本）', exact: true }).click()
  await page.getByRole('button', { name: '保存草稿' }).click(); await expect.poll(() => state.saved).toBe(1)
  const data = state.draft.document.nodes.find(n => n.kind === 'DATA')!
  expect(data.operationCode).toBe('customerData'); expect(data.operationVersion).toBe(1)
  expect(state.draft.document.nodes.find(n => n.kind === 'END')!.inputs.name).toEqual({ kind: 'NODE', nodeId: data.id, path: ['data', 'name'] })
  expect(JSON.stringify(state.draft.document)).not.toContain('definition_json')
  state.dataOperations.list = [{ ...state.dataOperations.list[0]!, id: '82', code: 'anotherOperation', name: '其他数据' }]
  await page.reload(); await page.getByRole('button', { name: '打开画布' }).click()
  await page.locator('.node-list button').filter({ hasText: '获取数据' }).click()
  const operation = page.locator('.el-select').filter({ has: page.getByRole('combobox', { name: '选择数据操作', exact: true }) })
  await expect(operation).toContainText('客户数据 · STATIC')
  const version = page.locator('.el-select').filter({ has: page.getByRole('combobox', { name: '数据操作固定版本', exact: true }) })
  await expect(version).toContainText('v1')
  await page.getByRole('combobox', { name: '选择数据操作', exact: true }).click()
  await expect(page.getByRole('option', { name: '其他数据 · STATIC' })).toBeVisible()
  await page.getByRole('combobox', { name: '选择数据操作', exact: true }).press('Escape')
  await expect(operation).toContainText('客户数据 · STATIC')
  await expect(page.getByText('草稿已保存', { exact: true })).toBeVisible()
})

test('extracts a selected fragment, selects a component version and undoes the replacement', async ({ page }) => {
  const state = await setup(page)
  state.draft.document.outputSchema = { type: 'object', properties: { name: { type: 'string' } }, required: ['name'] }
  state.draft.document.nodes.splice(1, 0, { id: 'clean', name: '清洗姓名', kind: 'MAP', x: 240, y: 180, inputs: { name: { kind: 'INPUT', path: ['name'], steps: [{ function: 'TRIM', version: 1 }] } }, outputSchema: state.draft.document.outputSchema })
  state.draft.document.nodes.find(n => n.kind === 'END')!.inputs.name = { kind: 'NODE', nodeId: 'clean', path: ['name'] }
  state.draft.document.edges = [{ id: 'a', source: 'start', target: 'clean', port: 'NEXT' }, { id: 'b', source: 'clean', target: 'end', port: 'NEXT' }]
  await page.goto('/engine/flows'); await page.getByRole('button', { name: '打开画布' }).click()
  await page.getByRole('button', { name: '选择片段', exact: true }).click()
  const selection = page.getByRole('checkbox', { name: '封装选择清洗姓名' })
  await page.locator('.el-checkbox').filter({ has: selection }).click()
  await expect(selection).toBeChecked()
  await page.getByRole('button', { name: '提取为组件（1）' }).click()
  const extraction = page.getByRole('dialog', { name: '提取为组件', exact: true })
  await extraction.getByRole('textbox', { name: '封装组件名称' }).fill('客户标准化'); await extraction.getByRole('textbox', { name: '封装组件编码' }).fill('normalize_customer')
  await extraction.getByRole('button', { name: '检查选区与接口' }).click(); await expect(extraction.getByRole('textbox', { name: '公开输入in1字段名' })).toHaveValue('name')
  await extraction.getByRole('textbox', { name: '公开输入in1字段名' }).fill('customerName'); await expect(extraction.getByRole('button', { name: '发布组件并替换' })).toBeDisabled()
  await extraction.getByRole('button', { name: '检查选区与接口' }).click(); await expect(extraction.getByRole('button', { name: '发布组件并替换' })).toBeEnabled()
  await extraction.getByRole('button', { name: '发布组件并替换' }).click(); await expect(extraction).not.toBeVisible(); await expect(page.getByRole('textbox', { name: '步骤名称' })).toHaveValue('客户标准化')
  expect(state.extractions).toHaveLength(1); expect(state.extractions[0]?.inputNames.in1).toBe('customerName'); await expect(page.getByRole('button', { name: '撤销', exact: true })).toBeEnabled()
  await page.getByRole('combobox', { name: '组件固定版本' }).press('ArrowDown'); await page.getByRole('option', { name: 'v2', exact: true }).click()
  await expect(page.getByText('有未保存修改', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '撤销', exact: true }).click(); await expect(page.getByText('草稿已保存', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '撤销', exact: true }).click(); await expect(page.getByText('有未保存修改', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '保存草稿', exact: true }).click(); await expect.poll(() => state.saved).toBe(1)
  expect(state.draft.document.nodes.some(n => n.id === 'clean')).toBe(true); expect(state.draft.document.nodes.some(n => n.kind === 'COMPONENT')).toBe(false)
  expect(state.components).toHaveLength(2)
})


test('business flow JSON round trip keeps dropped nodes disconnected', async ({ page }, info) => {
  const state = await setup(page)
  await page.goto('/engine/flows'); await page.getByRole('button', { name: '打开画布', exact: true }).click()
  const previous = structuredClone(state.draft.document.edges)
  const button = page.getByRole('button', { name: '字段映射', exact: true })
  if (info.project.name === 'chromium') await button.dragTo(page.locator('.canvas-shell'), { targetPosition: { x: 140, y: 220 } })
  else await button.click()
  await page.getByRole('button', { name: 'JSON 协议' }).click()
  const editor = page.getByRole('textbox', { name: '规则 JSON' })
  const document: BusinessFlowDocument = JSON.parse(await editor.inputValue())
  expect(document.edges).toEqual(previous)
  const node = document.nodes.find(n => n.kind === 'MAP')!
  document.edges = [{ id: 'first', source: 'start', target: node.id, port: 'NEXT' }, { id: 'last', source: node.id, target: 'end', port: 'NEXT' }]
  await editor.fill(JSON.stringify(document)); await page.getByRole('button', { name: '应用 JSON 到画布' }).click()
  await page.getByRole('button', { name: '保存草稿', exact: true }).click(); await expect.poll(() => state.saved).toBe(1)
  expect(state.draft.document.edges).toEqual(document.edges)
})

test('imported references immediately expose their real parameter controls', async ({ page }, info) => {
  test.skip(info.project.name !== 'chromium', 'The complete editor is verified once on desktop Chrome.')
  const { draft } = await setup(page)
  const schema = { type: 'object', properties: {}, additionalProperties: false }
  const requests: string[] = []
  const reply = (data: unknown) => ({ code: 200, msg: 'ok', data })
  const reference = (code: string) => ({ id: code, code, name: code, description: '', category: '', type: 'STATIC', definitionHash: 'hash', version: 1,
    inputSchema: { type: 'object', properties: { argument: { type: 'string', title: `${code}参数` } } }, outputSchema: schema, permissions: ['component:use', 'datasource:use'] })
  await page.route('**/api/engine/business-components/contracts/**', route => { requests.push('component'); return route.fulfill({ json: reply(reference('component')) }) })
  await page.route('**/api/engine/data-operations/contracts/**', route => { requests.push('operation'); return route.fulfill({ json: reply(reference('operation')) }) })
  await page.route('**/api/engine/business-components/component/versions', route => route.fulfill({ json: reply([reference('component')]) }))
  await page.route('**/api/engine/data-operations/operation/versions', route => route.fulfill({ json: reply([reference('operation')]) }))
  await page.goto('/engine/flows'); await page.getByRole('button', { name: '打开画布' }).click()
  await page.getByRole('button', { name: 'JSON 协议', exact: true }).click()
  await page.getByRole('textbox', { name: '规则 JSON' }).fill(JSON.stringify({ ...draft.document, nodes: [...draft.document.nodes,
    { id: 'C_reference', name: '引用组件', kind: 'COMPONENT', x: 400, y: 100, inputs: {}, componentCode: 'component', componentVersion: 1 },
    { id: 'D_reference', name: '引用数据', kind: 'DATA', x: 400, y: 300, inputs: {}, operationCode: 'operation', operationVersion: 1 }
  ] }))
  await page.getByRole('button', { name: '应用 JSON 到画布' }).click()
  await expect.poll(() => requests.sort()).toEqual(['component', 'operation'])
  const nodes = page.getByRole('navigation', { name: '节点列表', exact: true })
  await nodes.getByRole('button', { name: /^引用组件/ }).click()
  await expect(page.getByRole('combobox', { name: 'component参数来源方式' })).toBeVisible()
  await nodes.getByRole('button', { name: /^引用数据/ }).click()
  await expect(page.getByRole('combobox', { name: 'operation参数来源方式' })).toBeVisible()
})
