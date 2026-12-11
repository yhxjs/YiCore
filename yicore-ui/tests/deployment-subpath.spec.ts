import { mockAdministratorSession } from './helpers/auth-session'
/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { expect, test } from '@playwright/test'
import { hasMockSessionCookie, setMockSessionCookie } from './helpers/auth-session'

const ok = (data: unknown) => ({ code: 200, msg: 'ok', data })

test('a real subpath build preserves its base through navigation, refresh, 401, login and logout', async ({ page }) => {
  await setMockSessionCookie(page, 'subpath-session')
  let expired = false
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/auth/me') return route.fulfill({ json: { code: 200, msg: 'ok', data: mockAdministratorSession() } })
    if (path === '/api/auth/status') return route.fulfill({ json: ok({ initialized: true, authenticated: await hasMockSessionCookie(page) }) })
    if (path === '/api/auth/login') {
      expired = false
      return route.fulfill({ headers: { 'set-cookie': 'yicore_token=fresh-session; HttpOnly; SameSite=Strict; Path=/' }, json: ok({ username: 'alice' }) })
    }
    if (path === '/api/auth/logout' || (expired && path === '/api/engine/connections')) {
      return route.fulfill({ status: path.endsWith('/logout') ? 200 : 401, headers: { 'set-cookie': 'yicore_token=; HttpOnly; SameSite=Strict; Path=/; Max-Age=0' }, json: path.endsWith('/logout') ? ok(null) : { code: 401, msg: 'session revoked', data: null } })
    }
    return route.fulfill({ json: ok(path === '/api/engine/flows' || path === '/api/engine/connections'
      ? { list: [], total: 0, current: 1, size: 20, pages: 0 } : []) })
  })
  await page.goto('/console/engine/flows')
  await expect(page).toHaveURL(/\/console\/engine\/flows$/)
  await expect(page.getByRole('button', { name: '新建流程' })).toBeVisible()
  await page.reload()
  await expect(page.getByRole('button', { name: '新建流程' })).toBeVisible()
  // Real sidebar navigation must retain the prefix on both device layouts.
  const openMenu = page.getByRole('button', { name: '打开导航', exact: true })
  if (await openMenu.isVisible()) await openMenu.click()
  await page.getByRole('menuitem', { name: '数据连接', exact: true }).click()
  await expect(page).toHaveURL(/\/console\/engine\/connections$/)
  await page.reload()
  await expect(page.getByRole('button', { name: '新建连接' })).toBeVisible()
  expired = true
  await page.getByRole('textbox', { name: '搜索连接', exact: true }).press('Enter')
  await expect(page).toHaveURL(/\/console\/login\?redirect=/)
  await expect(page.getByRole('heading', { name: '登录' })).toBeVisible()
  await page.getByRole('textbox', { name: '用户名' }).fill('alice')
  await page.getByPlaceholder('请输入密码').fill('synthetic-password')
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page).toHaveURL(/\/console\/engine\/connections$/)
  await page.getByRole('button', { name: '打开用户菜单' }).click()
  await page.getByRole('menuitem', { name: '退出登录' }).click()
  await expect(page).toHaveURL(/\/console\/login$/)
  await page.reload()
  await expect(page.getByRole('heading', { name: '登录' })).toBeVisible()
})
