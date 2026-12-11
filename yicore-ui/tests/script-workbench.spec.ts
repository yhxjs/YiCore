import { mockAdministratorSession } from './helpers/auth-session'
/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { expect, test, type Locator, type Page } from '@playwright/test'

const api = (data: unknown) => ({ code: 200, msg: 'ok', data })

interface ScriptRecord {
  id: string
  scriptCode: string
  scriptName: string
  language: string
  scriptData: string
  sourceHash: string
  draftVersionNo: number
  publishedVersionNo: number
  publishStatus: string
  enable: number
  version: number
  updateBy: string
  updateTime: string
}

interface MockState {
  script: ScriptRecord
  updatePayload: Record<string, unknown> | null
  createPayload: Record<string, unknown> | null
  validatePayload: Record<string, unknown> | null
  publishPayload: Record<string, unknown> | null
  updateRequestCount: number
}

const createScript = (): ScriptRecord => ({
  id: '7',
  scriptCode: 'freight_calculator',
  scriptName: '订单运费计算',
  language: 'groovy',
  scriptData: [
    '// 订单运费计算规则',
    'def amount = (input.amount ?: 0) as BigDecimal',
    'def freeShipping = amount >= 99',
    'return [freight: freeShipping ? 0 : 12]'
  ].join('\n'),
  sourceHash: 'hash-7',
  draftVersionNo: 7,
  publishedVersionNo: 6,
  publishStatus: 'DIRTY',
  enable: 1,
  version: 3,
  updateBy: 'alice',
  updateTime: '2026-08-06 14:32:00'
})

async function mockScriptPlatform(page: Page, options: { holdUpdate?: boolean; holdCreate?: boolean; validationFailure?: boolean } = {}) {
  const state: MockState = {
    script: createScript(),
    updatePayload: null,
    createPayload: null,
    validatePayload: null,
    publishPayload: null,
    updateRequestCount: 0
  }
  const browserProblems: string[] = []
  let releaseUpdate: (() => void) | undefined
  const updateGate = options.holdUpdate
    ? new Promise<void>(resolve => { releaseUpdate = resolve })
    : Promise.resolve()
  let releaseCreate: (() => void) | undefined
  const createGate = options.holdCreate
    ? new Promise<void>(resolve => { releaseCreate = resolve })
    : Promise.resolve()

  page.on('pageerror', error => browserProblems.push(error.message))
  page.on('console', message => {
    if (message.type() === 'error' || message.type() === 'warning') {
      browserProblems.push(message.text())
    }
  })

  await page.addInitScript(() => {
    document.cookie = 'yicore_token=script-workbench-token; Path=/'
    localStorage.setItem('yicore_username', 'alice')
  })

  await page.route('**/api/**', async route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (path === '/api/auth/me') return route.fulfill({ json: { code: 200, msg: 'ok', data: mockAdministratorSession() } })
    if (path === '/api/auth/refresh') return route.fulfill({ json: { code: 200, msg: 'ok', data: null } })
    const method = request.method()

    if (path === '/api/auth/status') {
      return route.fulfill({ json: api({ initialized: true, authenticated: true }) })
    }
    if (path === '/api/engine/script/list') {
      return route.fulfill({
        json: api({ list: [state.script], total: 1, current: 1, size: 20, pages: 1 })
      })
    }
    if (path === '/api/engine/script/7' && method === 'GET') {
      return route.fulfill({ json: api(state.script) })
    }
    if (path === '/api/engine/script/authoring/7' && method === 'PUT') {
      const payload = request.postDataJSON() as Record<string, unknown>
      state.updatePayload = payload
      state.updateRequestCount += 1
      state.script = {
        ...state.script,
        ...payload,
        sourceHash: `hash-${state.script.draftVersionNo + 1}`,
        draftVersionNo: state.script.draftVersionNo + 1,
        publishStatus: 'DIRTY',
        version: state.script.version + 1,
        updateTime: '2026-08-06 15:06:00'
      }
      await updateGate
      return route.fulfill({ json: api(null) })
    }
    if (path === '/api/engine/script/authoring' && method === 'POST') {
      state.createPayload = request.postDataJSON() as Record<string, unknown>
      await createGate
      return route.fulfill({ json: api(null) })
    }
    if (path === '/api/engine/script/7/validate' && method === 'POST') {
      state.validatePayload = request.postDataJSON() as Record<string, unknown>
      state.script.publishStatus = options.validationFailure ? 'VALIDATE_FAILED' : 'READY_TO_PUBLISH'
      return route.fulfill({ json: api({
        versionNo: state.script.draftVersionNo,
        sourceHash: state.script.sourceHash,
        success: !options.validationFailure,
        errorCode: options.validationFailure ? 'SYNTAX_ERROR' : null,
        message: options.validationFailure ? 'unexpected token' : null,
        validatedAt: '2026-10-28T00:00:00Z'
      }) })
    }
    if (path === '/api/engine/script/7/publish' && method === 'POST') {
      state.publishPayload = request.postDataJSON() as Record<string, unknown>
      state.script.publishStatus = 'PUBLISHED'
      state.script.publishedVersionNo = state.script.draftVersionNo
      return route.fulfill({ json: api(null) })
    }
    if (path === '/api/engine/script/enable/7' && method === 'PUT') {
      state.script.enable = Number(new URL(request.url()).searchParams.get('enable'))
      return route.fulfill({ json: api(null) })
    }
    if (path === '/api/engine/script/7' && method === 'DELETE') {
      return route.fulfill({ json: api(null) })
    }
    return route.fulfill({ json: api(null) })
  })

  return { state, browserProblems, releaseUpdate: () => releaseUpdate?.(), releaseCreate: () => releaseCreate?.() }
}

function rowFor(page: Page, name: string): Locator {
  return page
    .locator('.art-table__desktop .el-table__row, .art-table__mobile-card')
    .filter({ hasText: name })
    .first()
}

async function openEditor(page: Page) {
  await page.goto('/engine/script')
  await rowFor(page, '订单运费计算')
    .getByRole('button', { name: '编辑订单运费计算', exact: true })
    .click()
  const workbench = page.getByTestId('script-workbench')
  await expect(workbench).toBeVisible()
  return workbench
}

async function expectPageFits(page: Page) {
  await expect.poll(() => page.evaluate(() => ({
    documentFits: document.documentElement.scrollWidth <= window.innerWidth,
    bodyFits: document.body.scrollWidth <= window.innerWidth
  }))).toEqual({ documentFits: true, bodyFits: true })
}

test.describe('Script workbench', () => {
  test('shows a failed validation receipt and keeps publishing disabled', async ({ page }) => {
    const { state, browserProblems } = await mockScriptPlatform(page, { validationFailure: true })
    const workbench = await openEditor(page)

    await workbench.getByRole('button', { name: '校验脚本', exact: true }).click()

    await expect(page.getByText('[SYNTAX_ERROR] unexpected token', { exact: true })).toBeVisible()
    await expect(page.getByText('脚本校验通过', { exact: true })).toHaveCount(0)
    await expect(workbench.getByText('最近一次校验未通过', { exact: true })).toBeVisible()
    await expect(workbench.getByRole('button', { name: '发布版本', exact: true })).toBeDisabled()
    expect(state.publishPayload).toBeNull()
    expect(browserProblems).toEqual([])
  })

  test('makes versions scannable and opens an immersive editor instead of a dialog', async ({ page }) => {
    const { browserProblems } = await mockScriptPlatform(page)
    await page.goto('/engine/script')

    await expect(page.getByRole('heading', { name: '脚本管理', exact: true })).toBeVisible()
    await expect(page.getByTestId('script-risk-note')).toBeVisible()
    await expect(rowFor(page, '订单运费计算').getByText('草稿 v7', { exact: true })).toBeVisible()
    await expect(rowFor(page, '订单运费计算').getByText('已发布 v6', { exact: true })).toBeVisible()

    await rowFor(page, '订单运费计算')
      .getByRole('button', { name: '编辑订单运费计算', exact: true })
      .click()
    const workbench = page.getByTestId('script-workbench')
    await expect(workbench).toBeVisible()
    await expect(page.locator('.el-dialog')).toHaveCount(0)
    await expect(workbench.getByRole('heading', { name: '订单运费计算', exact: true })).toBeVisible()
    await expect(workbench.getByLabel('脚本正文')).toHaveValue(/freeShipping/)
    await expect(workbench.getByText('发布流程', { exact: true })).toBeVisible()
    await expect(workbench.getByText('语法速查', { exact: true })).toBeVisible()
    await expectPageFits(page)
    expect(browserProblems).toEqual([])
  })

  test('keeps the editor open across save, validate, and publish', async ({ page }) => {
    const { state, browserProblems } = await mockScriptPlatform(page)
    const workbench = await openEditor(page)
    const editor = workbench.getByLabel('脚本正文')

    await editor.fill('return [ok: true]')
    await expect(workbench.getByText('有未保存修改', { exact: true })).toBeVisible()
    await expect(workbench.getByRole('button', { name: '校验脚本', exact: true })).toBeDisabled()
    await expect(workbench.getByRole('button', { name: '发布版本', exact: true })).toBeDisabled()

    await workbench.getByRole('button', { name: '保存草稿', exact: true }).click()
    await expect.poll(() => state.updatePayload).toMatchObject({ scriptData: 'return [ok: true]' })
    await expect(workbench).toBeVisible()
    await expect(workbench.getByText('草稿 v8', { exact: true }).first()).toBeVisible()
    await expect(workbench.getByRole('button', { name: '校验脚本', exact: true })).toBeEnabled()

    await workbench.getByRole('button', { name: '校验脚本', exact: true }).click()
    await expect.poll(() => state.validatePayload).toEqual({
      id: '7',
      versionNo: 8,
      sourceHash: 'hash-8'
    })
    await expect(workbench.getByRole('button', { name: '发布版本', exact: true })).toBeEnabled()

    await workbench.getByRole('button', { name: '发布版本', exact: true }).click()
    await page.getByRole('button', { name: '确认发布', exact: true }).click()
    await expect.poll(() => state.publishPayload).toEqual({
      id: '7',
      versionNo: 8,
      sourceHash: 'hash-8'
    })
    await expect(workbench.getByText('已发布', { exact: true }).first()).toBeVisible()
    await expect(workbench).toBeVisible()
    expect(browserProblems).toEqual([])
  })

  test('preserves edits made while save response is pending', async ({ page }) => {
    const platform = await mockScriptPlatform(page, { holdUpdate: true })
    const workbench = await openEditor(page)
    const editor = workbench.getByLabel('脚本正文')

    await editor.fill('return [saved: true]')
    await workbench.getByRole('button', { name: '保存草稿', exact: true }).click()
    await expect.poll(() => platform.state.updatePayload).toMatchObject({
      scriptData: 'return [saved: true]'
    })
    await editor.fill('return [editedDuringSave: true]')
    platform.releaseUpdate?.()

    await expect(workbench.getByText('草稿 v8', { exact: true }).first()).toBeVisible()
    await expect(editor).toHaveValue('return [editedDuringSave: true]')
    await expect(workbench.getByText('有未保存修改', { exact: true })).toBeVisible()
  })

  test('protects unsaved edits and supports keyboard saving', async ({ page }) => {
    const { state } = await mockScriptPlatform(page)
    const workbench = await openEditor(page)
    const editor = workbench.getByLabel('脚本正文')

    await editor.fill('return [changed: true]')
    await editor.evaluate(element => (element as HTMLTextAreaElement).setSelectionRange(0, 0))
    await editor.press('Tab')
    await expect(editor).toHaveValue('  return [changed: true]')
    await editor.press('Shift+Tab')
    await expect(editor).not.toBeFocused()
    await editor.focus()
    await editor.press('Escape')
    await editor.press('Tab')
    await expect(editor).not.toBeFocused()
    await workbench.getByRole('button', { name: '返回脚本列表', exact: true }).click()
    await expect(page.getByText('当前脚本有未保存修改，确认返回列表吗？', { exact: true }))
      .toBeVisible()
    await page.getByRole('button', { name: '继续编辑', exact: true }).click()
    await expect(workbench).toBeVisible()

    await editor.press(process.platform === 'darwin' ? 'Meta+s' : 'Control+s')
    await expect.poll(() => state.updateRequestCount).toBe(1)
    await expect(workbench.getByText('所有修改已保存', { exact: true })).toBeVisible()

    await editor.fill('return [discarded: true]')
    await workbench.getByRole('button', { name: '返回脚本列表', exact: true }).click()
    await page.getByRole('button', { name: '放弃修改', exact: true }).click()
    await expect(page.getByTestId('script-workbench')).toHaveCount(0)
    await expect(page.getByRole('heading', { name: '脚本管理', exact: true })).toBeVisible()
  })

  test('protects unsaved edits on SPA route navigation', async ({ page }) => {
    await mockScriptPlatform(page)
    const workbench = await openEditor(page)
    const editor = workbench.getByLabel('脚本正文')
    await editor.fill('return [routeGuard: true]')

    const openNavigation = page.getByRole('button', { name: '打开导航', exact: true })
    if (await openNavigation.isVisible()) await openNavigation.click()
    await page.getByRole('menuitem', { name: '执行轨迹', exact: true }).click()
    await expect(page.getByText('当前脚本有未保存修改，确认离开吗？', { exact: true }))
      .toBeVisible()
    await page.getByRole('button', { name: '继续编辑', exact: true }).click()
    await expect(page).toHaveURL(/\/engine\/script$/)
    await expect(editor).toHaveValue('return [routeGuard: true]')

    if (await openNavigation.isVisible()) await openNavigation.click()
    await page.getByRole('menuitem', { name: '执行轨迹', exact: true }).click()
    await page.getByRole('button', { name: '放弃修改', exact: true }).click()
    await expect(page).toHaveURL(/\/engine\/trace$/)
  })

  test('creates a script and returns to the refreshed list', async ({ page }) => {
    const { state } = await mockScriptPlatform(page)
    await page.goto('/engine/script')
    await page.getByRole('button', { name: '新增脚本', exact: true }).click()

    const workbench = page.getByTestId('script-workbench')
    await expect(workbench.getByRole('heading', { name: '新增脚本', exact: true })).toBeVisible()
    await expect(workbench.getByRole('button', { name: '校验脚本', exact: true })).toHaveCount(0)
    await workbench.getByLabel('脚本 Code').fill('member_discount')
    await workbench.getByLabel('脚本名称').fill('会员折扣')
    await workbench.getByLabel('脚本正文').fill('return [discount: 0.9]')
    await workbench.getByRole('button', { name: '创建脚本', exact: true }).click()

    await expect.poll(() => state.createPayload).toMatchObject({
      scriptCode: 'member_discount',
      scriptName: '会员折扣',
      language: 'groovy',
      scriptData: 'return [discount: 0.9]',
      enable: 1
    })
    await expect(page.getByTestId('script-workbench')).toHaveCount(0)
    await expect(page.getByRole('heading', { name: '脚本管理', exact: true })).toBeVisible()
  })

  test('freezes new-script inputs while creation is pending', async ({ page }) => {
    const platform = await mockScriptPlatform(page, { holdCreate: true })
    await page.goto('/engine/script')
    await page.getByRole('button', { name: '新增脚本', exact: true }).click()
    const workbench = page.getByTestId('script-workbench')
    const editor = workbench.getByLabel('脚本正文')
    await workbench.getByLabel('脚本 Code').fill('pending_script')
    await editor.fill('return 1')
    await workbench.getByRole('button', { name: '创建脚本', exact: true }).click()
    await expect.poll(() => platform.state.createPayload).toMatchObject({ scriptData: 'return 1' })
    try {
      await expect(editor).toHaveJSProperty('readOnly', true)
      await expect(workbench.getByLabel('脚本 Code')).toBeDisabled()
      await expect(workbench.getByLabel('脚本名称')).toBeDisabled()
      await expect(workbench.getByRole('combobox')).toBeDisabled()
      await expect(workbench.getByRole('switch')).toBeDisabled()
      await expect(workbench.getByRole('button', { name: '返回脚本列表', exact: true })).toBeDisabled()
      await editor.focus()
      await editor.press('2')
      await editor.press('Tab')
      await expect(editor).toHaveValue('return 1')
      await expect(workbench).toBeVisible()
    } finally {
      platform.releaseCreate()
    }
    await expect(workbench).toHaveCount(0)
  })

  test('keeps the workbench usable at intermediate and minimum widths', async ({ page }, testInfo) => {
    test.skip(testInfo.project.name !== 'chromium')
    const { browserProblems } = await mockScriptPlatform(page)

    for (const viewport of [
      { width: 1024, height: 768 },
      { width: 390, height: 844 },
      { width: 320, height: 700 }
    ]) {
      await page.setViewportSize(viewport)
      const workbench = await openEditor(page)
      await expect(workbench.getByLabel('脚本正文')).toBeVisible()
      await expect(workbench.getByRole('button', { name: '保存草稿', exact: true })).toBeVisible()
      await expectPageFits(page)

      const workbenchBox = await workbench.boundingBox()
      expect(workbenchBox?.x ?? -1).toBeGreaterThanOrEqual(0)
      expect((workbenchBox?.x ?? 0) + (workbenchBox?.width ?? 0)).toBeLessThanOrEqual(viewport.width + 1)

      if (viewport.width <= 767) {
        const targetHeights = await workbench.locator('button:visible').evaluateAll(elements =>
          elements.map(element => Math.round(element.getBoundingClientRect().height))
        )
        expect(targetHeights.length).toBeGreaterThan(0)
        expect(Math.min(...targetHeights)).toBeGreaterThanOrEqual(44)
        await expect.poll(() => workbench.getByLabel('脚本正文').evaluate(
          element => (element as HTMLTextAreaElement).scrollLeft
        )).toBe(0)
      }

    }

    expect(browserProblems).toEqual([])
  })
})
