import { mockAdministratorSession } from './helpers/auth-session'
/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { expect, test, type Page } from '@playwright/test'
import { hasMockSessionCookie } from './helpers/auth-session'
import { isExpectedBrowserNoise } from './helpers/browser-problems'

const api = (data: unknown) => ({ code: 200, msg: 'ok', data })

async function mockListPlatform(page: Page) {
  await page.route('**/api/auth/refresh', route => route.fulfill({ json: api(null) }))
  await page.addInitScript(() => {
    if (location.pathname !== '/login' && location.pathname !== '/init') {
      document.cookie = 'yicore_token=e2e-token; Path=/'
      localStorage.setItem('yicore_username', 'alice')
    }
  })
  await page.route('**/api/auth/me', route => route.fulfill({ json: { code: 200, msg: 'ok', data: mockAdministratorSession() } }))
  await page.route('**/api/auth/status', async route =>
    route.fulfill({ json: api({ initialized: true, authenticated: await hasMockSessionCookie(page) }) })
  )
  await page.route('**/api/engine/script/list**', route =>
    route.fulfill({
      json: api({
        list: [{
          id: '3',
          scriptCode: 'risk-score',
          scriptName: '风险评分',
          language: 'js',
          enable: 1,
          version: 2,
          draftVersionNo: 2,
          publishedVersionNo: 1,
          publishStatus: 'PUBLISHED',
          updateTime: '2026-08-04 10:00:00'
        }],
        total: 1,
        current: 1,
        size: 20, pages: 1
      })
    })
  )
  await page.route('**/api/engine/trace/list**', route =>
    route.fulfill({
      json: api({
        list: [{
          id: '4',
          traceId: 'trace-shell-1',
          chainName: 'Orders',
          executeMode: 'debug',
          traceStatus: 'COMPLETE',
          success: 1,
          durationMs: 18,
          operatorName: 'alice',
          startTime: '2026-08-04 10:00:00',
          errorMsg: null
        }],
        total: 1,
        current: 1,
        size: 20, pages: 1
      })
    })
  )
  await page.route('**/api/engine/trace/summary**', route =>
    route.fulfill({
      json: api({
        totalCount: 1,
        attentionCount: 0,
        failedCount: 0,
        slowCount: 0,
        abnormalCount: 0,
        slowThresholdMs: 500
      })
    })
  )

}

async function expectDesktopTableFits(page: Page) {
  const scrollWrap = page.locator('.art-table__desktop .el-scrollbar__wrap')
  await expect(scrollWrap).toHaveCount(1)
  await expect.poll(() => scrollWrap.evaluate(
    element => element.scrollWidth <= element.clientWidth
  )).toBe(true)

  const firstRow = page.locator('.art-table__desktop .el-table__body tr').first()
  await expect(firstRow).toBeVisible()
  await expect.poll(async () => (await firstRow.boundingBox())?.height ?? 0)
    .toBeLessThanOrEqual(60)
  await expect.poll(() => page.locator('.art-table__desktop .el-tag').evaluateAll(tags =>
    tags.every(tag => getComputedStyle(tag).opacity === '1')
  )).toBe(true)
}

async function expectTagsSettled(page: Page, selector: string) {
  await expect.poll(() => page.locator(selector).evaluateAll(tags =>
    tags.every(tag => getComputedStyle(tag).opacity === '1')
  )).toBe(true)
}

test('mobile navigation scrolls on short screens and restores focus when dismissed', async ({ page }, testInfo) => {
  test.skip(testInfo.project.name !== 'mobile-chromium')
  await mockListPlatform(page)
  await page.route('**/api/system/audit**', route => route.fulfill({ json: api({ list: [], total: 0, current: 1, size: 20, pages: 0 }) }))
  await page.setViewportSize({ width: 320, height: 480 })
  await page.goto('/engine/script')

  const toggle = page.getByRole('button', { name: '打开导航', exact: true })
  await toggle.tap()
  const sidebar = page.getByTestId('app-sidebar')
  const menu = sidebar.locator('.aside-menu')
  await expect.poll(() => menu.evaluate(element => ({
    scrollable: getComputedStyle(element).overflowY,
    fits: element.getBoundingClientRect().bottom <= window.innerHeight
  }))).toEqual({ scrollable: 'auto', fits: true })
  await expect(sidebar.getByRole('button', { name: '关闭导航', exact: true })).toBeFocused()
  await expect(page.locator('.app-workspace')).toHaveAttribute('inert', '')
  await page.keyboard.press('Escape')
  await expect(toggle).toBeFocused()

  await toggle.tap()
  await menu.evaluate(element => { element.scrollTop = element.scrollHeight })
  const audit = sidebar.getByRole('menuitem', { name: '操作审计' })
  await expect(audit).toBeInViewport({ ratio: 1 })
  await audit.tap()
  await expect(page).toHaveURL(/\/system\/audit$/)
  await expect(sidebar).toHaveAttribute('aria-hidden', 'true')
  await expect(page.locator('.app-workspace')).not.toHaveAttribute('inert')
  await toggle.tap()
  await audit.tap()
  await expect(sidebar).toHaveAttribute('aria-hidden', 'true')
})

test('mobile pagination fits a long result set and still changes pages', async ({ page }, testInfo) => {
  test.skip(testInfo.project.name !== 'mobile-chromium')
  await mockListPlatform(page)
  await page.route('**/api/engine/script/list**', route => {
    const current = Number(new URL(route.request().url()).searchParams.get('current') || 1)
    return route.fulfill({ json: api({ list: [], total: 500, current, size: 20, pages: 25 }) })
  })
  await page.setViewportSize({ width: 320, height: 700 })
  await page.goto('/engine/script')
  const pagination = page.locator('.art-table__pagination')
  await expect(pagination.getByRole('status')).toHaveText('1 / 25 页')
  await expect.poll(() => pagination.evaluate(element => element.scrollWidth <= element.clientWidth)).toBe(true)
  await pagination.locator('.btn-next').tap()
  await expect(pagination.getByRole('status')).toHaveText('2 / 25 页')
  await pagination.locator('.btn-prev').tap()
  await expect(pagination.getByRole('status')).toHaveText('1 / 25 页')
})

test('desktop page size control has a name and changes the requested page size', async ({ page }, testInfo) => {
  test.skip(testInfo.project.name !== 'chromium')
  await mockListPlatform(page)
  await page.route('**/api/engine/script/list**', route => {
    const params = new URL(route.request().url()).searchParams
    return route.fulfill({ json: api({ list: [], total: 500, current: Number(params.get('current') || 1), size: Number(params.get('size') || 20), pages: Math.ceil((500) / (Number(params.get('size') || 20))) }) })
  })
  await page.goto('/engine/script')
  const requested = page.waitForRequest(request => request.url().includes('/api/engine/script/list') && new URL(request.url()).searchParams.get('size') === '30')
  await page.getByRole('combobox', { name: '每页条数', exact: true }).press('ArrowDown')
  await page.getByRole('option', { name: '30 条/页', exact: true }).click()
  expect(new URL((await requested).url()).searchParams.get('current')).toBe('1')
  await expect(page.locator('.art-table__page-size')).toContainText('30 条/页')
})

test('application shell and list surfaces stay usable at every configured viewport', async ({ page }, testInfo) => {
  const consoleProblems: string[] = []
  page.on('console', message => {
    if (message.type() === 'error' || message.type() === 'warning') {
      if (!isExpectedBrowserNoise(message.text())) consoleProblems.push(message.text())
    }
  })
  await mockListPlatform(page)

  await page.goto('/engine/script')
  await expect(page.getByText('risk-score', { exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: '新增脚本' })).toHaveClass(/el-button--primary/)
  const scriptSurface =
    testInfo.project.name === 'mobile-chromium'
      ? page.getByTestId('mobile-table-list')
      : page.locator('.art-table__desktop .el-table__body-wrapper')
  await expect(scriptSurface).toBeVisible()
  await expect(scriptSurface.getByText('js', { exact: true })).toBeVisible()
  await expect(scriptSurface.getByText('启用', { exact: true })).toBeVisible()
  if (testInfo.project.name === 'mobile-chromium') {
    await expect(page.locator('.art-table-header__count')).toHaveText('共 1 条')
    await expect(scriptSurface.locator('.art-table__mobile-badges')).toBeVisible()
    await expect(scriptSurface.locator('.art-table__mobile-badges')).toContainText('已发布')
    await expectTagsSettled(page, '.art-table__mobile .el-tag')
  } else {
    await expectDesktopTableFits(page)
  }

  await page.goto('/engine/trace')
  await expect(page.getByText('trace-shell-1', { exact: true })).toBeVisible()
  const traceSurface = page.getByTestId('trace-inbox')
  await expect(traceSurface).toBeVisible()
  await expect(traceSurface.getByText('执行成功', { exact: true })).toBeVisible()
  await expect(traceSurface.locator('.inbox-total')).toHaveText('1 条')
  if (testInfo.project.name === 'mobile-chromium') {
    await expect(page.getByTestId('trace-inline-inspector')).toHaveCount(0)
  } else {
    await expect(page.getByTestId('trace-inline-inspector')).toBeVisible()
  }
  await expect.poll(() => page.evaluate(() =>
    document.documentElement.scrollWidth <= window.innerWidth
  )).toBe(true)

  expect(consoleProblems).toEqual([])

})

test('workspace keeps overflow inside the table at intermediate and minimum widths', async ({ page }, testInfo) => {
  test.skip(testInfo.project.name !== 'chromium')
  await mockListPlatform(page)

  for (const viewport of [
    { width: 1024, height: 768, name: 'tablet' },
    { width: 390, height: 844, name: 'mobile' },
    { width: 320, height: 700, name: 'minimum' }
  ]) {
    await page.setViewportSize({ width: viewport.width, height: viewport.height })
    await page.goto('/engine/script')
    await expect(page.getByText('risk-score', { exact: true })).toBeVisible()
    if (viewport.width < 768) {
      const badges = page.locator('.art-table__mobile-badges')
      await expect(badges).toContainText('启用')
      await expect(badges).toContainText('已发布')
      await expect.poll(async () => {
        const box = await badges.boundingBox()
        return (box?.width ?? 0) > 0 && (box?.height ?? 0) > 0
      }).toBe(true)
      await expectTagsSettled(page, '.art-table__mobile .el-tag')
    }
    await expect.poll(() => page.evaluate(() =>
      document.documentElement.scrollWidth <= window.innerWidth
    )).toBe(true)
  }

  await page.emulateMedia({ reducedMotion: 'reduce' })
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/engine/script')
  await expect.poll(() => page.getByTestId('app-sidebar').evaluate(element =>
    getComputedStyle(element).transitionDuration
      .split(',')
      .every(duration => Number.parseFloat(duration) <= 0.00001)
  )).toBe(true)
})

test('authenticated shell toggles and restores the blue-slate dark theme', async ({ page }) => {
  await mockListPlatform(page)
  await page.goto('/engine/script')

  const root = page.locator('html')
  await expect(root).not.toHaveClass(/dark/)

  await page.getByRole('button', { name: '切换为暗色模式' }).click()

  await expect(root).toHaveClass(/dark/)
  await expect(page.getByRole('button', { name: '切换为浅色模式' })).toBeVisible()
  expect(await page.evaluate(() => localStorage.getItem('sys-theme'))).toBe('dark')
  await expect.poll(() => page.evaluate(() => ({
    page: getComputedStyle(document.documentElement).getPropertyValue('--yc-color-page').trim(),
    surface: getComputedStyle(document.documentElement)
      .getPropertyValue('--yc-color-surface').trim(),
    text: getComputedStyle(document.documentElement).getPropertyValue('--yc-color-text').trim()
  }))).toEqual({ page: '#101722', surface: '#1b2533', text: '#edf2f8' })
  await expectTagsSettled(page, '.el-tag:visible')
  const visibleTags = page.locator('.el-tag:visible')
  await expect(visibleTags).toHaveCount(2)
  expect(await page.evaluate(() => {
    const style = getComputedStyle(document.documentElement)
    return {
      success: style.getPropertyValue('--el-color-success').trim(),
      successLight9: style.getPropertyValue('--el-color-success-light-9').trim(),
      primary: style.getPropertyValue('--el-color-primary').trim(),
      primaryLight9: style.getPropertyValue('--el-color-primary-light-9').trim()
    }
  })).toEqual({
    success: '#68d8b0',
    successLight9: '#1c2518',
    primary: '#82aaff',
    primaryLight9: '#22375e'
  })
  await expect.poll(() => visibleTags.evaluateAll(tags => tags.map(tag => {
    const style = getComputedStyle(tag)
    return {
      text: tag.textContent?.trim(),
      color: style.color,
      backgroundColor: style.backgroundColor,
      opacity: style.opacity,
      visibility: style.visibility
    }
  }))).toEqual([
    {
      text: 'js',
      color: 'rgb(184, 195, 210)',
      backgroundColor: 'rgb(34, 46, 62)',
      opacity: '1',
      visibility: 'visible'
    },
    {
      text: '已发布',
      color: 'rgb(104, 216, 176)',
      backgroundColor: 'rgb(28, 37, 24)',
      opacity: '1',
      visibility: 'visible'
    }
  ])

  await page.reload()

  await expect(root).toHaveClass(/dark/)
  await expect(page.getByRole('button', { name: '切换为浅色模式' })).toBeVisible()
  await expectTagsSettled(page, '.el-tag:visible')

  await page.evaluate(() => { document.cookie = 'yicore_token=; Max-Age=0; Path=/' })
  await page.goto('/login')

  await expect(page.getByTestId('auth-shell')).toBeVisible()
  await expect(root).not.toHaveClass(/dark/)
  expect(await page.evaluate(() => localStorage.getItem('sys-theme'))).toBe('dark')
})
