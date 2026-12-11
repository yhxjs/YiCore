import { mockAdministratorSession } from './helpers/auth-session'
/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { expect, test, type Page, type Route } from '@playwright/test'
import { hasMockSessionCookie, setMockSessionCookie } from './helpers/auth-session'

const api = (data: unknown) => ({ code: 200, msg: 'ok', data })

async function mockAuthPlatform(page: Page, startsInitialized: boolean) {
  let initialized = startsInitialized
  await page.route('**/api/auth/me', route => route.fulfill({ json: { code: 200, msg: 'ok', data: mockAdministratorSession() } }))
  await page.route('**/api/auth/status', async route =>
    route.fulfill({ json: api({ initialized, authenticated: await hasMockSessionCookie(page) }) })
  )
  await page.route('**/api/auth/login', route => route.fulfill({
    headers: { 'set-cookie': 'yicore_token=e2e-token; HttpOnly; SameSite=Strict; Path=/' },
    json: api({ username: 'alice' })
  }))
  await page.route('**/api/auth/logout', route => route.fulfill({
    headers: { 'set-cookie': 'yicore_token=; HttpOnly; SameSite=Strict; Path=/; Max-Age=0' },
    json: api(null)
  }))
  await page.route('**/api/auth/init', route => {
    initialized = true
    return route.fulfill({ json: api(null) })
  })
  await page.route('**/api/engine/flows**', route =>
    route.fulfill({ json: api({ list: [], total: 0, current: 1, size: 20, pages: 0 }) })
  )
}

async function expectPageFits(page: Page) {
  await expect.poll(() => page.evaluate(() => ({
    documentFits: document.documentElement.scrollWidth <= window.innerWidth,
    bodyFits: document.body.scrollWidth <= window.innerWidth
  }))).toEqual({ documentFits: true, bodyFits: true })
}

test('login keeps the approved structure and flowing data path', async ({ page }, testInfo) => {
  const consoleProblems: string[] = []
  page.on('console', message => {
    if (message.type() === 'error' || message.type() === 'warning') {
      consoleProblems.push(message.text())
    }
  })
  await mockAuthPlatform(page, true)
  await page.goto('/login?redirect=/engine/flows')

  await expect(page.getByRole('heading', { name: '登录' })).toBeVisible()
  await expect(page.getByText('奕枢 YiCore')).toBeVisible()
  const shell = page.getByTestId('auth-shell')
  const identity = shell.locator('.auth-shell__identity')
  const workspace = shell.locator('.auth-shell__workspace')
  const flow = shell.locator('.auth-shell__flow')
  const mark = shell.locator('img.auth-shell__mark')
  await expect(shell).toBeVisible()
  await expect(mark).toBeVisible()
  await expect.poll(() => mark.evaluate((image: HTMLImageElement) => ({
    complete: image.complete,
    naturalWidth: image.naturalWidth,
    naturalHeight: image.naturalHeight
  }))).toEqual({ complete: true, naturalWidth: 512, naturalHeight: 512 })

  if (testInfo.project.name === 'mobile-chromium') {
    await expect.poll(() => identity.evaluate(element =>
      getComputedStyle(element).minHeight
    )).toBe('112px')
    await expect(flow).toBeHidden()
    const controls = shell.locator('.el-input__wrapper, button[type="submit"]')
    for (const control of await controls.all()) {
      await expect.poll(async () => (await control.boundingBox())?.height ?? 0).toBeGreaterThanOrEqual(44)
    }
  } else {
    await expect(flow).toBeVisible()
    const nodes = flow.locator('[data-flow-node]')
    await expect(nodes).toHaveCount(5)
    await expect(nodes).toHaveText(['调用方', '入口', '条件', '脚本', '轨迹'])
    await expect(flow.locator('[data-flow-path="return"]')).toHaveCount(2)
    await expect(flow.locator('.auth-flow__status')).toHaveCount(0)
    await expect(flow).not.toContainText('异步回调')

    const [identityBox, workspaceBox, flowBox] = await Promise.all([
      identity.boundingBox(),
      workspace.boundingBox(),
      flow.boundingBox()
    ])
    expect(identityBox?.width).toBeGreaterThan(320)
    expect(workspaceBox?.width).toBeGreaterThan(identityBox?.width ?? 0)
    expect(flowBox?.width).toBeGreaterThanOrEqual(440)
    expect(Math.abs(
      (flowBox?.x ?? 0) + (flowBox?.width ?? 0) / 2
      - ((identityBox?.x ?? 0) + (identityBox?.width ?? 0) / 2)
    )).toBeLessThanOrEqual(1)

    const packetColors = await Promise.all(
      ['request', 'condition', 'script', 'return'].map(kind =>
        flow.locator(`[data-flow-packet="${kind}"]`).first().evaluate(element =>
          getComputedStyle(element).fill
        )
      )
    )
    expect(new Set(packetColors).size).toBe(4)

    const scanDurations = await flow
      .locator('.auth-flow__scan, .auth-flow__return-scan')
      .evaluateAll(elements =>
        elements.map(element => Number.parseFloat(getComputedStyle(element).animationDuration))
      )
    expect(scanDurations).toContain(0.95)
    expect(scanDurations).toContain(1.25)
    expect(scanDurations.every(duration => duration > 0 && duration <= 1.25)).toBe(true)

    const packetDurations = await flow.locator('animateMotion').evaluateAll(elements =>
      elements.map(element => Number.parseFloat(element.getAttribute('dur') ?? '0'))
    )
    expect(packetDurations).toEqual([0.72, 1.35, 1.35, 1.45, 1.45, 2.05])

    await page.emulateMedia({ reducedMotion: 'reduce' })
    await expect.poll(() => flow.locator('.auth-flow__scan').first().evaluate(element =>
      getComputedStyle(element).animationName
    )).toBe('none')
    await expect.poll(() => flow.locator('.auth-flow__return-scan').evaluate(element =>
      getComputedStyle(element).animationName
    )).toBe('none')
    await expect.poll(() => flow.locator('[data-flow-packet="request"]').evaluate(element =>
      getComputedStyle(element).display
    )).toBe('none')
    await page.emulateMedia({ reducedMotion: 'no-preference' })

    await page.setViewportSize({ width: 1024, height: 768 })
    await expect.poll(() => shell.locator('.auth-shell__content').evaluate(element =>
      Math.round(element.getBoundingClientRect().width)
    )).toBeLessThanOrEqual(360)
  }

  await expectPageFits(page)
  await page.getByLabel('用户名').fill('alice')
  await page.getByLabel('密码').fill('secret1')
  await page.getByLabel('密码').press('Enter')
  await expect(page).toHaveURL(/\/engine\/flows$/)
  expect(consoleProblems).toEqual([])
})

test('initialization validates passwords and returns to login', async ({ page }) => {
  await mockAuthPlatform(page, false)
  await page.goto('/login')
  await expect(page).toHaveURL(/\/init$/)
  await expect(page.getByRole('heading', { name: '初始化管理员' })).toBeVisible()

  await page.getByLabel('初始化凭证').fill('bootstrap-token')
  await page.getByLabel('用户名').fill('admin')
  await page.getByLabel('密码', { exact: true }).fill('strong-password-123')
  await page.getByLabel('确认密码').fill('strong-password-456')
  await page.getByRole('button', { name: '完成初始化' }).click()
  await expect(page.getByText('两次密码不一致')).toBeVisible()
  await expectPageFits(page)

  await page.getByLabel('确认密码').fill('strong-password-123')
  await page.getByRole('button', { name: '完成初始化' }).click()
  await expect(page).toHaveURL(/\/login$/)
})

for (const failure of ['503', 'network interruption', 'timeout']) {
  test(`auth status ${failure} preserves the session and retries the original location`, async ({ page }) => {
    if (failure === 'timeout') test.setTimeout(60_000)
    await mockAuthPlatform(page, true)
    await page.goto('/login')
    await setMockSessionCookie(page, 'e2e-token')

    let statusRequests = 0
    let protectedRequests = 0
    let ready = false
    let pendingRetry: Route | undefined
    await page.route('**/api/auth/me', route => route.fulfill({ json: { code: 200, msg: 'ok', data: mockAdministratorSession() } }))
  await page.route('**/api/auth/status', route => {
      statusRequests += 1
      if (ready) {
        pendingRetry = route
        return
      }
      if (failure === '503') {
        return route.fulfill({ status: 503, json: { code: 503, msg: '服务暂不可用' } })
      }
      if (failure === 'network interruption') return route.abort('internetdisconnected')
      // Leave the request pending so the real HTTP client timeout fires.
    })
    page.on('request', request => {
      if (new URL(request.url()).pathname === '/api/engine/flows') protectedRequests += 1
    })

    const target = '/engine/flows?source=auth-retry#workspace'
    await page.goto(target)
    const heading = page.getByText('认证服务暂时不可用', { exact: true })
    const retry = page.getByRole('button', { name: '重试连接' })
    await expect(heading).toBeVisible({ timeout: failure === 'timeout' ? 35_000 : 5_000 })
    await expect(page).toHaveURL(url =>
      url.pathname === '/login' && url.searchParams.get('redirect') === target
        && url.searchParams.get('authStatus') === 'unavailable'
    )
    expect(await hasMockSessionCookie(page)).toBe(true)
    expect(statusRequests).toBe(1)
    expect(protectedRequests).toBe(0)
    await expect(page.getByLabel('用户名')).toBeVisible()
    await expectPageFits(page)

    if (failure === '503') {
      await retry.click()
      await expect.poll(() => statusRequests).toBe(2)
      await expect(retry).toBeEnabled()
      await expect(heading).toBeVisible()
      await page.reload()
      await expect(heading).toBeVisible()
      expect(statusRequests).toBe(2)
    }

    const requestsBeforeRetry = statusRequests
    ready = true
    await retry.click()
    await expect.poll(() => pendingRetry !== undefined).toBe(true)
    await expect(retry).toBeDisabled()
    await expect(retry).toHaveAttribute('aria-busy', 'true')
    expect(statusRequests).toBe(requestsBeforeRetry + 1)
    await pendingRetry!.fulfill({ json: api({ initialized: true, authenticated: true }) })

    await expect(page).toHaveURL(url => url.pathname + url.search + url.hash === target)
    await expect.poll(() => protectedRequests).toBeGreaterThan(0)
    expect(await hasMockSessionCookie(page)).toBe(true)
  })
}

for (const [endpoint, response] of [
  ['protected', 'HTTP 401'],
  ['protected', 'business 401'],
  ['status', 'HTTP 401'],
  ['status', 'business 401']
]) {
  test(`${endpoint} ${response} still clears credentials and requires login`, async ({ page }) => {
    await mockAuthPlatform(page, true)
    await page.goto('/login')
    await setMockSessionCookie(page, 'expired-e2e-token')
    const pattern = endpoint === 'status' ? '**/api/auth/status' : '**/api/engine/flows**'
    await page.route(pattern, route => route.fulfill({
      status: response === 'HTTP 401' ? 401 : 200,
      headers: { 'set-cookie': 'yicore_token=; HttpOnly; SameSite=Strict; Path=/; Max-Age=0' },
      json: { code: 401, msg: '登录已过期', data: null }
    }))

    await page.goto('/engine/flows')

    await expect.poll(() => new URL(page.url()).pathname).toBe('/login')
    await expect(page.getByRole('heading', { name: '登录', exact: true })).toBeVisible()
    expect(await hasMockSessionCookie(page)).toBe(false)
    await expect(page.getByRole('heading', { name: '服务暂不可用' })).toHaveCount(0)
    await expect(page.getByText('认证服务暂时不可用')).toHaveCount(0)
  })
}

test('guests can retry a status failure before logging in to their original target', async ({ page }) => {
  await mockAuthPlatform(page, true)
  let available = false
  let statusRequests = 0
  await page.route('**/api/auth/me', route => route.fulfill({ json: { code: 200, msg: 'ok', data: mockAdministratorSession() } }))
  await page.route('**/api/auth/status', async route => {
    statusRequests += 1
    return available
      ? route.fulfill({ json: api({ initialized: true, authenticated: await hasMockSessionCookie(page) }) })
      : route.fulfill({ status: 503, json: { code: 503, msg: '服务暂不可用' } })
  })

  const target = '/engine/flows?source=guest-retry#workspace'
  await page.goto(target)
  const alert = page.locator('.auth-status-alert')
  const retry = page.getByRole('button', { name: '重试连接' })
  await expect(alert).toContainText('认证服务暂时不可用')
  await expect(page).toHaveURL(url =>
    url.pathname === '/login' && url.searchParams.get('redirect') === target
  )
  expect(statusRequests).toBe(1)
  await expectPageFits(page)
  await expect(page.locator('.el-message')).toHaveCount(0)

  await retry.click()
  await expect.poll(() => statusRequests).toBe(2)
  await expect(retry).toBeEnabled()
  await expect(alert).toBeVisible()

  available = true
  await retry.click()
  await expect(alert).toHaveCount(0)
  await expect(page).toHaveURL(url =>
    url.pathname === '/login'
      && url.searchParams.get('redirect') === target
      && !url.searchParams.has('authStatus')
  )
  await page.getByLabel('用户名').fill('alice')
  await page.getByLabel('密码').fill('secret1')
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page).toHaveURL(url => url.pathname + url.search + url.hash === target)
})

test('initialization can resume after a status failure', async ({ page }) => {
  await mockAuthPlatform(page, false)
  let available = false
  await page.route('**/api/auth/me', route => route.fulfill({ json: { code: 200, msg: 'ok', data: mockAdministratorSession() } }))
  await page.route('**/api/auth/status', route => available
    ? route.fulfill({ json: api({ initialized: false }) })
    : route.fulfill({ status: 503, json: { code: 503, msg: '服务暂不可用' } })
  )

  await page.goto('/init')
  await expect(page.getByRole('heading', { name: '服务暂不可用' })).toBeVisible()
  await expect(page.getByLabel('初始化凭证')).toHaveCount(0)

  available = true
  await page.getByRole('button', { name: '重试', exact: true }).click()
  await expect(page).toHaveURL(/\/init$/)
  await expect(page.getByLabel('初始化凭证')).toBeVisible()
})
