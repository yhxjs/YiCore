/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { isExpectedBrowserNoise } from './helpers/browser-problems'
import { expect, test, type Page } from '@playwright/test'
import { mockAdministratorSession, hasMockSessionCookie, setMockSessionCookie } from './helpers/auth-session'

const ok = (data: unknown) => ({ code: 200, msg: 'ok', data })
const clearCookie = 'yicore_token=; HttpOnly; SameSite=Strict; Path=/; Max-Age=0'

async function mockSessionContract(page: Page, initialState: 'valid' | 'revoked' | 'unavailable') {
  const state = { current: initialState, statusRequests: 0, protectedRequests: 0 }
  await page.route('**/api/auth/me', route => route.fulfill({ json: { code: 200, msg: 'ok', data: mockAdministratorSession() } }))
  await page.route('**/api/auth/status', async route => {
    state.statusRequests += 1
    if (state.current === 'unavailable') {
      await route.fulfill({ status: 503, json: { code: 503, msg: '认证服务暂时不可用', data: null } })
      return
    }
    const hasCookie = await hasMockSessionCookie(page)
    const authenticated = state.current === 'valid' && hasCookie
    await route.fulfill({
      headers: hasCookie && !authenticated ? { 'set-cookie': clearCookie } : {},
      json: ok({ initialized: true, authenticated })
    })
  })
  await page.route('**/api/auth/login', async route => {
    state.current = 'valid'
    await route.fulfill({
      headers: { 'set-cookie': 'yicore_token=fresh-session; HttpOnly; SameSite=Strict; Path=/' },
      json: ok({ username: 'alice' })
    })
  })
  await page.route('**/api/auth/logout', route => route.fulfill({
    status: 401,
    headers: { 'set-cookie': clearCookie },
    json: { code: 401, msg: '令牌无效或已撤销', data: null }
  }))
  await page.route('**/api/engine/flows**', async route => {
    state.protectedRequests += 1
    if (state.current === 'valid' && state.protectedRequests === 1 && initialState === 'valid') {
      state.current = 'revoked'
    }
    if (state.current === 'revoked') {
      await route.fulfill({
        status: 401,
        headers: { 'set-cookie': clearCookie },
        json: { code: 401, msg: '令牌无效或已撤销', data: null }
      })
      return
    }
    await route.fulfill({ json: ok({ list: [], total: 0, current: 1, size: 20, pages: 0 }) })
  })
  return state
}

test('a revoked HttpOnly session stays on login and accepts a fresh session', async ({ page }) => {
  const state = await mockSessionContract(page, 'valid')
  await setMockSessionCookie(page, 'old-session')
  await page.goto('/engine/flows')

  await expect(page.getByRole('heading', { name: '登录' })).toBeVisible()
  await expect.poll(() => hasMockSessionCookie(page)).toBe(false)
  await page.reload()
  await expect(page.getByRole('heading', { name: '登录' })).toBeVisible()
  expect(state.protectedRequests).toBe(1)
  expect(state.statusRequests).toBeLessThanOrEqual(3)

  await page.getByRole('textbox', { name: '用户名' }).fill('alice')
  await page.getByPlaceholder('请输入密码').fill('synthetic-password')
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page).toHaveURL(/\/engine\/flows$/)
  await expect(page.getByRole('button', { name: '新建流程' })).toBeVisible()
  await expect.poll(() => hasMockSessionCookie(page)).toBe(true)
})

test('status clears an already revoked cookie before entering protected pages', async ({ page }) => {
  const state = await mockSessionContract(page, 'revoked')
  await setMockSessionCookie(page, 'revoked-session')
  await page.goto('/engine/flows')

  await expect(page.getByRole('heading', { name: '登录' })).toBeVisible()
  await expect.poll(() => hasMockSessionCookie(page)).toBe(false)
  expect(state.protectedRequests).toBe(0)
})

test('a storage outage preserves the HttpOnly session and retry restores the protected page', async ({ page }) => {
  const state = await mockSessionContract(page, 'unavailable')
  await setMockSessionCookie(page, 'valid-session')
  await page.goto('/engine/flows')

  await expect(page.getByText('认证服务暂时不可用', { exact: true }).first()).toBeVisible()
  expect(await hasMockSessionCookie(page)).toBe(true)
  state.current = 'valid'
  await page.getByRole('button', { name: '重试连接' }).click()
  await expect(page).toHaveURL(/\/engine\/flows$/)
  await expect(page.getByRole('button', { name: '新建流程' })).toBeVisible()
  expect(await hasMockSessionCookie(page)).toBe(true)
})

test.describe('authoring session exit', () => {
  const schema = { type: 'object', properties: {}, additionalProperties: false }
  const document = { documentVersion: '2.0', inputSchema: schema, outputSchema: schema, nodes: [
    { id: 'start', name: '输入', kind: 'START', x: 200, y: 100, inputs: {} },
    { id: 'end', name: '输出', kind: 'END', x: 200, y: 300, inputs: {} }
  ], edges: [] }
  const flow = { id: '1', code: 'flow', name: '测试流程', revision: 1, documentHash: 'hash', document, diagnostics: [], validation: null, publishedVersion: null, permissions: ['flow:read', 'flow:edit'] }
  const component = { id: '1', revision: 1, draft: { code: 'component', name: '测试组件', description: '', category: '', document }, rules: { revision: 1, documentHash: 'hash', diagnostics: [], validation: null, publishedVersion: null }, permissions: ['component:edit', 'component:implementation:read'], publishedVersion: null }
  const script = { id: '7', scriptCode: 'orders', scriptName: '测试脚本', language: 'groovy', scriptData: 'return 1', sourceHash: 'hash', draftVersionNo: 1, publishedVersionNo: 1, publishStatus: 'PUBLISHED', enable: 1, version: 1, permissions: ['script:read', 'script:edit'] }
  async function platform(page: Page) {
    const state = { authenticated: true }, problems: string[] = []
    page.on('pageerror', error => { if (!isExpectedBrowserNoise(error.message)) problems.push(error.message) })
    await page.route('**/api/**', route => {
      const path = new URL(route.request().url()).pathname
      const reply = (data: unknown) => route.fulfill({ json: ok(data) })
      if (path === '/api/auth/status') return reply({ initialized: true, authenticated: state.authenticated })
      if (path === '/api/auth/me') return state.authenticated ? reply(mockAdministratorSession()) : route.fulfill({ status: 401, json: { code: 401, msg: '会话已失效', data: null } })
      if (path === '/api/auth/logout') { state.authenticated = false; return reply(null) }
      if (path === '/api/auth/refresh') return reply(null)
      if (path === '/api/engine/flows') return reply({ list: [flow], total: 1, current: 1, size: 20, pages: 1 })
      if (path === '/api/engine/flows/1') return reply(flow)
      if (path === '/api/engine/business-components/authoring') return reply({ list: [component], total: 1, current: 1, size: 20, pages: 1 })
      if (path === '/api/engine/business-components/1/authoring') return reply(component)
      if (path === '/api/engine/business-components' || path === '/api/engine/data-operations') return reply({ list: [], total: 0, current: 1, size: 30, pages: 0 })
      if (path === '/api/engine/script/list') return reply({ list: [script], total: 1, current: 1, size: 20, pages: 1 })
      if (path === '/api/engine/script/7') return reply(script)
      return reply([])
    })
    return { state, problems }
  }
  async function dirtyEditor(page: Page, kind: 'flow' | 'component' | 'script') {
    await page.goto(`/engine/${kind === 'flow' ? 'flows' : kind === 'component' ? 'components' : 'script'}`)
    if (kind === 'script') {
      await page.getByRole('button', { name: '编辑测试脚本', exact: true }).click()
      await page.getByLabel('脚本正文').fill('return 2')
    } else {
      if (kind === 'component') { await page.getByRole('tab', { name: '组件开发' }).click(); await page.getByRole('button', { name: '编排规则' }).click() }
      else await page.getByRole('button', { name: '打开画布' }).click()
      await page.getByRole('button', { name: '编辑信息' }).click()
      await page.getByRole('textbox', { name: kind === 'component' ? '组件名称' : '流程名称', exact: true }).fill('未保存修改')
      await page.getByRole('button', { name: '确定', exact: true }).click()
    }
    await expect(page.getByText('有未保存修改', { exact: true }).first()).toBeVisible()
  }
  for (const kind of ['flow', 'component', 'script'] as const) {
    for (const ending of ['logout', '401'] as const) {
      test(`${kind} dirty editor releases native beforeunload after ${ending}`, async ({ page }, info) => {
        test.skip(info.project.name !== 'chromium', 'Native browser dialogs are verified once on desktop Chrome.')
        const { state, problems } = await platform(page)
        await dirtyEditor(page, kind)
        const unload = page.waitForEvent('dialog')
        await page.evaluate(() => { setTimeout(() => window.location.reload(), 0) })
        const dialog = await unload; expect(dialog.type()).toBe('beforeunload'); await dialog.dismiss()
        const unexpected: string[] = []
        page.on('dialog', dialog => { unexpected.push(dialog.type()); void dialog.dismiss() })
        if (ending === 'logout') {
          await page.getByRole('button', { name: '打开用户菜单' }).click()
          await page.getByRole('menuitem', { name: '退出登录' }).click()
        } else {
          state.authenticated = false
          await page.evaluate(() => window.dispatchEvent(new Event('yicore:permissions-changed')))
        }
        await expect(page.getByRole('heading', { name: '登录', exact: true })).toBeVisible()
        expect(unexpected).toEqual([])
        expect(problems).toEqual([])
      })
    }
  }

})

async function openWorkspace(page: Page) {
  const state = { refreshes: 0, permissionChecks: 0, expired: false }
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname
    let data: unknown = null
    if (path === '/api/auth/status') data = { initialized: true, authenticated: !state.expired }
    else if (path === '/api/auth/me') {
      state.permissionChecks++
      data = mockAdministratorSession()
    } else if (path === '/api/auth/refresh') {
      state.refreshes++
      if (state.expired) {
        await route.fulfill({ status: 401, json: { code: 401, msg: '会话已过期', data: null } })
        return
      }
      await route.fulfill({
        headers: { 'set-cookie': 'yicore_token=renewed-test-session; HttpOnly; SameSite=Strict; Path=/; Max-Age=86400' },
        json: { code: 200, msg: 'ok', data: null }
      })
      return
    } else data = { list: [], total: 0, current: 1, size: 20, pages: 0 }
    await route.fulfill({ json: { code: 200, msg: 'ok', data } })
  })
  await setMockSessionCookie(page, 'test-session')
  await page.clock.install()
  await page.goto('/engine/flows')
  await expect(page.getByRole('button', { name: '新建流程', exact: true })).toBeVisible()
  return state
}

test('idle permission polling does not renew; keyboard and pointer activity renew with throttling', async ({ page }) => {
  const state = await openWorkspace(page)
  const initialChecks = state.permissionChecks
  await page.clock.fastForward(10 * 60_000)
  await expect.poll(() => state.permissionChecks).toBeGreaterThan(initialChecks)
  expect(state.refreshes).toBe(0)

  await page.keyboard.press('Shift')
  await expect.poll(() => state.refreshes).toBe(1)
  await page.mouse.move(300, 200)
  await page.keyboard.press('Shift')
  expect(state.refreshes).toBe(1)
  await page.clock.fastForward(5 * 60_000)
  await page.keyboard.press('Shift')
  await expect.poll(() => state.refreshes).toBe(2)

  await page.clock.fastForward(25 * 60 * 60_000)
  expect(state.refreshes).toBe(2)
  await page.mouse.move(320, 220)
  await expect.poll(() => state.refreshes).toBe(3)
})

test('an expired session returns to login when activity attempts renewal', async ({ page }) => {
  const state = await openWorkspace(page)
  state.expired = true
  await page.keyboard.press('Shift')
  await expect.poll(() => state.refreshes).toBe(1)
  await expect(page.getByRole('heading', { name: '登录', exact: true })).toBeVisible()
  await page.clock.fastForward(10 * 60_000)
  await page.keyboard.press('Shift')
  expect(state.refreshes).toBe(1)
})
