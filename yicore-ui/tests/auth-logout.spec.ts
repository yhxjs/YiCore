/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { expect, test, type Page, type TestInfo } from '@playwright/test'
import { hasMockSessionCookie, mockAdministratorSession, setMockSessionCookie } from './helpers/auth-session'

const ok = (data: unknown) => ({ code: 200, msg: 'ok', data })
const clearCookie = 'yicore_token=; HttpOnly; SameSite=Strict; Path=/; Max-Age=0'
const targetUrl = (info: TestInfo, path: string) => new URL(path, String(info.project.use.baseURL)).href
const gate = () => {
  let release = () => undefined as void
  const promise = new Promise<void>(resolve => { release = resolve })
  return { promise, release }
}

async function mockPlatform(page: Page) {
  const state = { authenticated: true, statusRequests: 0 }
  await setMockSessionCookie(page, 'valid-audit-session')
  await page.addInitScript(() => localStorage.setItem('yicore_username', 'alice'))
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/auth/me') return route.fulfill({ json: { code: 200, msg: 'ok', data: mockAdministratorSession() } })
    if (path === '/api/auth/status') {
      state.statusRequests += 1
      return route.fulfill({ json: ok({ initialized: true, authenticated: state.authenticated && await hasMockSessionCookie(page) }) })
    }
    if (path === '/api/auth/logout') {
      state.authenticated = false
      return route.fulfill({ headers: { 'set-cookie': clearCookie }, json: ok(null) })
    }
    if (path === '/api/auth/login') {
      state.authenticated = true
      return route.fulfill({ headers: { 'set-cookie': 'yicore_token=fresh-session; HttpOnly; SameSite=Strict; Path=/' }, json: ok({ username: 'alice' }) })
    }
    if (path === '/api/engine/flows') return route.fulfill({ json: ok({ list: [], total: 0, current: 1, size: 20, pages: 0 }) })
    return route.fulfill({ json: ok([]) })
  })
  return state
}

async function requestLogout(page: Page) {
  await page.getByRole('button', { name: '打开用户菜单' }).click()
  await page.getByRole('menuitem', { name: '退出登录' }).click()
}

for (const failure of ['503', 'network interruption', 'timeout'] as const) {
  test(`failed logout ${failure} keeps the HttpOnly session visible and can retry`, async ({ page }, info) => {
    const state = await mockPlatform(page)
    const pending = gate()
    const problems: string[] = []
    page.on('pageerror', error => problems.push(error.message))
    let retry = false
    await page.route('**/api/auth/logout', async route => {
      if (retry) {
        state.authenticated = false
        return route.fulfill({ headers: { 'set-cookie': clearCookie }, json: ok(null) })
      }
      if (failure === '503') return route.fulfill({ status: 503, json: { code: 503, msg: 'temporarily unavailable', data: null } })
      if (failure === 'network interruption') return route.abort('failed')
      await pending.promise
      // The timeout may already have aborted this transport.
      await route.fulfill({ json: ok(null) }).catch(() => undefined)
    })
    const target = targetUrl(info, 'engine/flows')
    await page.goto(target)
    await expect(page.getByRole('button', { name: '新建流程' })).toBeVisible()
    const initialStatusRequests = state.statusRequests
    await requestLogout(page)

    const alert = page.getByTestId('logout-failure')
    await expect(alert).toBeVisible()
    await expect(alert).toContainText(failure === 'timeout' ? '超时' : '退出失败')
    await expect(page).toHaveURL(target)
    expect(await hasMockSessionCookie(page)).toBe(true)
    expect(await page.evaluate(() => document.cookie)).not.toContain('yicore_token')
    expect(await page.evaluate(() => localStorage.getItem('yicore_username'))).toBe('alice')
    expect(state.statusRequests).toBe(initialStatusRequests)
    pending.release()
    retry = true
    await alert.getByRole('button', { name: '重试退出' }).click()
    await expect(page).toHaveURL(targetUrl(info, 'login'))
    await expect(page.getByRole('heading', { name: '登录' })).toBeVisible()
    expect(await hasMockSessionCookie(page)).toBe(false)
    await page.reload()
    await expect(page.getByRole('heading', { name: '登录' })).toBeVisible()
    expect(problems).toEqual([])
  })
}

for (const status of [200, 401]) {
  test(`confirmed logout ${status} blocks refresh and direct protected access`, async ({ page }, info) => {
    const state = await mockPlatform(page)
    await page.route('**/api/auth/logout', route => {
      state.authenticated = false
      return route.fulfill({ status, headers: { 'set-cookie': clearCookie }, json: status === 200 ? ok(null) : { code: 401, msg: 'session revoked', data: null } })
    })
    await page.goto(targetUrl(info, 'engine/flows'))
    await requestLogout(page)
    await expect(page.getByRole('heading', { name: '登录' })).toBeVisible()
    expect(await hasMockSessionCookie(page)).toBe(false)
    await page.reload()
    await expect(page.getByRole('heading', { name: '登录' })).toBeVisible()
    await page.goto(targetUrl(info, 'engine/data-operations'))
    await expect(page.getByRole('heading', { name: '登录' })).toBeVisible()
  })
}

