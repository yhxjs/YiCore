import { mockAdministratorSession } from './helpers/auth-session'
/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { expect, test, type Page } from '@playwright/test'

import type { InteractionConsumerView } from '../src/api/engine/interaction-config'
import { isExpectedBrowserNoise } from './helpers/browser-problems'

const api = (data: unknown) => ({ code: 200, msg: 'ok', data })

const consumer = {
  id: '7',
  revision: 0,
  consumerCode: 'settlement',
  consumerName: '结算平台',
  cryptoSuite: 'RSA_AES',
  callbackOrigin: 'https://callback.example.com',
  environmentCode: 'production',
  consumerPublicKey: '-----BEGIN PUBLIC KEY-----\nconsumer\n-----END PUBLIC KEY-----',
  consumerKeyFingerprint: 'consumer-key-fingerprint',
  allowedChainCodes: [], ownKeySource: 'CONSUMER',
  enable: 1,
  updateTime: '2026-08-31T08:00:00Z'
} satisfies InteractionConsumerView

async function mockInteractionConfig(page: Page) {
  await page.route('**/api/auth/refresh', route => route.fulfill({ json: api(null) }))
  await page.addInitScript(() => {
    document.cookie = 'yicore_token=interaction-e2e-token; Path=/'
    localStorage.setItem('yicore_username', 'alice')
  })
  await page.route('**/api/auth/me', route => route.fulfill({ json: { code: 200, msg: 'ok', data: mockAdministratorSession() } }))
  await page.route('**/api/auth/status', route =>
    route.fulfill({ json: api({ initialized: true, authenticated: true }) })
  )
  await page.route('**/api/engine/interaction-config/**', route => {
    const url = new URL(route.request().url())
    if (url.pathname.endsWith('/consumers')) {
      return route.fulfill({
        json: api({ list: [consumer], total: 1, current: 1, size: 10, pages: 1 })
      })
    }
    if (url.pathname.endsWith('/keys/global')) {
      return route.fulfill({
        json: api([
          {
            scopeType: 'GLOBAL',
            scopeRef: 'GLOBAL',
            cryptoSuite: 'RSA_AES',
            configured: true,
            masterKeyConfigured: true,
            publicKeyPem: 'rsa-public-key',
            keyFingerprint: 'rsa-key-fingerprint',
            keyVersion: '2094135910020898816'
          },
          {
            scopeType: 'GLOBAL',
            scopeRef: 'GLOBAL',
            cryptoSuite: 'SM2_SM4',
            configured: true,
            masterKeyConfigured: true,
            publicKeyPem: 'sm2-public-key',
            keyFingerprint: 'sm2-key-fingerprint',
            keyVersion: '2094135910020898816'
          }
        ])
      })
    }
    if (url.pathname.endsWith('/keys/status')) {
      return route.fulfill({
        json: api({
          scopeType: 'CONSUMER',
          scopeRef: 'settlement',
          cryptoSuite: 'RSA_AES',
          configured: true,
          masterKeyConfigured: true,
          keyFingerprint: 'consumer-key-fingerprint',
          keyVersion: '2094135910020898816'
        })
      })
    }
    return route.fulfill({ status: 404, json: api(null) })
  })
}

async function expectPageFits(page: Page) {
  await expect.poll(() => page.evaluate(() => ({
    documentFits: document.documentElement.scrollWidth <= window.innerWidth,
    bodyFits: document.body.scrollWidth <= window.innerWidth
  }))).toEqual({ documentFits: true, bodyFits: true })
}

test('administrator explicitly selects the flows a webhook consumer may execute', async ({ page }, info) => {
  await mockInteractionConfig(page)
  let granted: string[] | undefined
  await page.route('**/api/engine/interaction-config/flow-choices**', route => route.fulfill({ json: api([{ code: 'order-entry', name: '订单受理' }]) }))
  await page.route('**/api/engine/interaction-config/consumers/7', route => {
    if (route.request().method() === 'PUT') granted = route.request().postDataJSON().allowedChainCodes as string[]
    return route.fulfill({ json: api({ ...consumer, allowedChainCodes: granted || [] }) })
  })
  await page.goto('/engine/interaction-config')
  const surface = info.project.name === 'mobile-chromium'
    ? page.getByTestId('mobile-table-list') : page.locator('.art-table__desktop .el-table__body tr').filter({ hasText: 'settlement' })
  await surface.getByRole('button', { name: '编辑', exact: true }).click()
  const drawer = page.getByRole('dialog', { name: '编辑使用方', exact: true })
  await expect(drawer.getByText('尚未授权流程，此使用方暂时不能发起执行。')).toBeVisible()
  await drawer.getByRole('combobox', { name: '授权流程' }).press('ArrowDown')
  await page.getByRole('option', { name: '订单受理' }).click()
  await drawer.getByRole('combobox', { name: '授权流程' }).press('Escape')
  await drawer.getByRole('button', { name: '保存', exact: true }).click()
  await expect.poll(() => granted).toEqual(['order-entry'])
})

test('unsaved one-time private key blocks back and refresh until safe-save acknowledgement', async ({ page }, testInfo) => {
  test.skip(testInfo.project.name !== 'chromium', 'private key navigation coverage runs once')
  await mockInteractionConfig(page)
  await page.route('**/api/engine/flows**', route => route.fulfill({
    json: api({ list: [], total: 0, current: 1, size: 20, pages: 0 })
  }))
  let release!: () => void
  let generating = false
  const generated = new Promise<void>(resolve => { release = resolve })
  await page.route('**/api/engine/interaction-config/keys/generate', async route => {
    generating = true
    await generated
    await route.fulfill({ json: api({
      scopeType: 'GLOBAL', scopeRef: 'GLOBAL', cryptoSuite: 'RSA_AES',
      publicKeyPem: 'test-public-key', privateKeyPem: 'PRIVATE_KEY_FOR_NAVIGATION_TEST',
      keyFingerprint: 'test-fingerprint',
      keyVersion: '2094135910020898816'
    }) })
  })
  try {
    await page.goto('/engine/flows')
    await page.getByRole('menuitem', { name: '交互配置', exact: true }).click()
    await page.getByRole('tab', { name: '我方全局密钥' }).click()
    const row = page.getByRole('tabpanel', { name: '我方全局密钥' })
      .locator('.art-table__desktop .el-table__row').filter({ hasText: 'RSA / AES' })
    await row.getByRole('button', { name: '重新生成', exact: true }).click()
    await expect.poll(() => generating).toBe(true)
    await page.evaluate(() => window.history.back())
    await expect(page.locator('.el-message--warning')).toContainText('密钥操作尚未完成')
    await expect(page).toHaveURL(/\/engine\/interaction-config$/)
    release()

    const privateKey = page.getByRole('textbox', { name: '一次性私钥' })
    await expect(privateKey).toHaveValue('PRIVATE_KEY_FOR_NAVIGATION_TEST')
    const refreshDialog = page.waitForEvent('dialog')
    // The navigation is deliberately cancelled, so do not await a new load event.
    await page.evaluate(() => { setTimeout(() => window.location.reload(), 0) })
    const dialog = await refreshDialog
    expect(dialog.type()).toBe('beforeunload')
    await dialog.dismiss()
    await expect(privateKey).toHaveValue('PRIVATE_KEY_FOR_NAVIGATION_TEST')
    await page.evaluate(() => window.history.back())
    await expect(page.getByText('请先保存私钥并点击“我已安全保存”后再离开', { exact: true })).toBeVisible()
    await expect(page).toHaveURL(/\/engine\/interaction-config$/)

    await page.getByRole('button', { name: '我已安全保存', exact: true }).click()
    await expect(privateKey).toBeHidden()
    expect(await page.evaluate(() => {
      const event = new Event('beforeunload', { cancelable: true })
      window.dispatchEvent(event)
      return event.defaultPrevented
    })).toBe(false)
    await page.evaluate(() => window.history.back())
    await expect(page).toHaveURL(/\/engine\/flows$/)
  } finally {
    release()
  }
})

test('late consumer save refreshes the list without closing a new drawer', async ({ page }, testInfo) => {
  await mockInteractionConfig(page)
  let releaseSave: () => void = () => {}
  const saveGate = new Promise<void>(resolve => { releaseSave = resolve })
  let saveStarted = false
  let saved = false
  const updatedName = '已更新的结算平台'
  await page.route(url => url.pathname === '/api/engine/interaction-config/consumers', route =>
    route.fulfill({
      json: api({
        list: [{ ...consumer, consumerName: saved ? updatedName : consumer.consumerName }],
        total: 1, current: 1, size: 10, pages: 1
      })
    })
  )
  await page.route('**/api/engine/interaction-config/consumers/7', async route => {
    if (route.request().method() === 'PUT') {
      saveStarted = true
      await saveGate
      saved = true
    }
    return route.fulfill({ json: api(consumer) })
  })
  try {
    await page.goto('/engine/interaction-config')
    const consumerSurface = testInfo.project.name === 'mobile-chromium'
      ? page.getByRole('tabpanel', { name: '使用方配置' }).getByTestId('mobile-table-list')
      : page.locator('.art-table__desktop .el-table__body tr').filter({ hasText: 'settlement' })
    await consumerSurface.getByRole('button', { name: '编辑', exact: true }).click()
    const edit = page.getByRole('dialog', { name: '编辑使用方', exact: true })
    await edit.getByRole('button', { name: '保存', exact: true }).click()
    await expect.poll(() => saveStarted).toBe(true)
    await edit.getByRole('button', { name: '取消', exact: true }).click()
    await expect(edit).toBeHidden()
    await page.getByTestId('add-consumer').click()
    const add = page.getByRole('dialog', { name: '新增使用方', exact: true })
    const nameInput = add.getByPlaceholder('业务系统名称')
    await nameInput.fill('新使用方的未保存内容')
    releaseSave()
    await expect(consumerSurface).toContainText(updatedName)
    await expect(add).toBeVisible()
    await expect(nameInput).toHaveValue('新使用方的未保存内容')
    await expect(add.getByRole('button', { name: '保存', exact: true })).toBeEnabled()
  } finally {
    releaseSave()
  }
})

test('interaction configuration remains complete and responsive', async ({ page }, testInfo) => {
  const browserProblems: string[] = []
  page.on('console', message => {
    if (message.type() === 'error' || message.type() === 'warning') {
      if (!isExpectedBrowserNoise(message.text())) browserProblems.push(message.text())
    }
  })
  page.on('pageerror', error => {
    if (!isExpectedBrowserNoise(error.message)) browserProblems.push(error.message)
  })
  await mockInteractionConfig(page)

  if (testInfo.project.name === 'mobile-chromium') {
    await page.setViewportSize({ width: 390, height: 844 })
  }
  await page.goto('/engine/interaction-config')

  await expect(page.locator('.page-title')).toHaveText('业务接入')
  await expect(page.getByText('结算平台', { exact: true })).toBeVisible()
  await expect(page.getByText('使用专属密钥', { exact: true })).toBeVisible()
  await expectPageFits(page)

  await page.getByRole('button', { name: 'Demo' }).click()
  for (const language of ['Java', 'Python', 'Node.js', 'Go']) {
    await expect(page.getByRole('menuitem', { name: language })).toBeVisible()
  }
  await page.keyboard.press('Escape')

  const consumerSurface = testInfo.project.name === 'mobile-chromium'
    ? page.getByTestId('mobile-table-list')
    : page.locator('.art-table__desktop .el-table__body tr').filter({ hasText: 'settlement' })
  await consumerSurface.getByRole('button', { name: '密钥' }).click()
  const keyDialog = page.getByRole('dialog', { name: /专属密钥/ })
  await expect(keyDialog).toContainText('settlement')
  await expect(keyDialog.getByRole('button', { name: '删除专属密钥' })).toBeVisible()
  await keyDialog.getByRole('button', { name: '关闭', exact: true }).click()

  await page.getByTestId('add-consumer').click()
  const drawer = page.getByRole('dialog', { name: '新增使用方' })
  await expect(drawer).toBeVisible()
  const drawerBox = await drawer.boundingBox()
  expect(drawerBox).not.toBeNull()
  if (testInfo.project.name === 'mobile-chromium') {
    expect(Math.abs((drawerBox?.width ?? 0) - 390)).toBeLessThanOrEqual(1)
  } else {
    expect(Math.abs((drawerBox?.width ?? 0) - 640)).toBeLessThanOrEqual(1)
  }
  await drawer.getByRole('button', { name: '取消', exact: true }).click()

  await page.getByRole('tab', { name: '我方全局密钥' }).click()
  const globalKeysPanel = page.getByRole('tabpanel', { name: '我方全局密钥' })
  const globalKeysSurface = testInfo.project.name === 'mobile-chromium'
    ? globalKeysPanel.getByTestId('mobile-table-list')
    : globalKeysPanel.locator('.art-table__desktop .el-table__body-wrapper')
  await expect(globalKeysSurface.getByText('RSA / AES', { exact: true }).first()).toBeVisible()
  await expect(globalKeysSurface.getByText('SM2 / SM4', { exact: true }).first()).toBeVisible()
  await expectPageFits(page)
  expect(browserProblems).toEqual([])

})
