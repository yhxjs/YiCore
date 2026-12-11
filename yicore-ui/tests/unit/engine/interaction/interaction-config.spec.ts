/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus, { ElMessage, ElMessageBox, type UploadFile, type UploadRawFile } from 'element-plus'
import { computed } from 'vue'
import { installTestSession } from '../../fixtures/session'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const state = vi.hoisted(() => ({ mobile: false }))

vi.mock('@vueuse/core', async () => {
  const vue = await vi.importActual<typeof import('vue')>('vue')
  return { useMediaQuery: () => vue.computed(() => state.mobile) }
})

const interactionApi = vi.hoisted(() => ({
  createInteractionConsumer: vi.fn(),
  deleteInteractionConsumer: vi.fn(),
  deleteInteractionKey: vi.fn(),
  downloadInteractionDemo: vi.fn(),
  fetchGlobalInteractionKeys: vi.fn(),
  fetchInteractionConsumer: vi.fn(),
  fetchInteractionConsumers: vi.fn(),
  fetchInteractionKeyStatus: vi.fn(),
  generateInteractionKey: vi.fn(),
  importInteractionKey: vi.fn(),
  setInteractionConsumerEnabled: vi.fn(),
  updateInteractionConsumer: vi.fn()
}))

vi.mock('@/api/engine/interaction-config', () => interactionApi)

import type { InteractionConsumerView, InteractionKeyStatusView } from '@/api/engine/interaction-config'
import type { InteractionConfigController } from '@/views/engine/interaction/use-interaction-config'

import InteractionConfigPage from '@/views/engine/interaction/index.vue'

const consumer = {
  id: '7',
  revision: 0,
  consumerCode: 'settlement',
  consumerName: '结算平台',
  cryptoSuite: 'RSA_AES' as const,
  callbackOrigin: 'https://callback.example.com',
  environmentCode: 'production' as const,
  consumerPublicKey: '-----BEGIN PUBLIC KEY-----\nconsumer\n-----END PUBLIC KEY-----',
  consumerKeyFingerprint: 'consumer-fingerprint',
  allowedChainCodes: [], ownKeySource: 'GLOBAL' as const,
  enable: 1 as const,
  updateTime: '2026-08-31T08:00:00Z'
}

const globalKeys: InteractionKeyStatusView[] = [
  {
    scopeType: 'GLOBAL' as const,
    scopeRef: 'GLOBAL',
    cryptoSuite: 'RSA_AES' as const,
    configured: true,
    masterKeyConfigured: true,
    publicKeyPem: 'rsa-public',
    keyFingerprint: 'rsa-fingerprint'
  },
  {
    scopeType: 'GLOBAL' as const,
    scopeRef: 'GLOBAL',
    cryptoSuite: 'SM2_SM4' as const,
    configured: false,
    masterKeyConfigured: true
  }
]

async function mountPage() {
  const wrapper = mount(InteractionConfigPage, {
    attachTo: document.body,
    global: { plugins: [ElementPlus, installTestSession(['interaction:read', 'interaction:manage'], { superAdmin: true })] }
  })
  await flushPromises()
  return wrapper
}

function deferredConsumer() {
  let resolve!: (value: InteractionConsumerView) => void
  const promise = new Promise<InteractionConsumerView>(done => { resolve = done })
  return { promise, resolve }
}

function deferredKeyStatus() {
  let resolve!: (value: InteractionKeyStatusView) => void
  const promise = new Promise<InteractionKeyStatusView>(done => { resolve = done })
  return { promise, resolve }
}

function deferredKeyList() {
  let resolve!: (value: InteractionKeyStatusView[]) => void
  const promise = new Promise<InteractionKeyStatusView[]>(done => { resolve = done })
  return { promise, resolve }
}

/** jsdom 的 File 不实现 Blob.text()，显式注入读取行为 */
function uploadFileWithText(pem: string, text: () => Promise<string>): UploadFile {
  const raw = new File([pem], 'public.pem') as UploadRawFile
  raw.text = text
  return { raw } as unknown as UploadFile
}

function consumerController(wrapper: Awaited<ReturnType<typeof mountPage>>) {
  return wrapper.findComponent({ name: 'InteractionConsumersPanel' })
    .props('controller') as InteractionConfigController
}

describe('interaction configuration page', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    state.mobile = false
    interactionApi.fetchInteractionConsumers.mockResolvedValue({
      list: [consumer],
      total: 1,
      current: 1,
      size: 10,
      pages: 1
    })
    interactionApi.fetchGlobalInteractionKeys.mockResolvedValue(globalKeys)
    interactionApi.fetchInteractionConsumer.mockResolvedValue(consumer)
    interactionApi.fetchInteractionKeyStatus.mockResolvedValue({
      scopeType: 'CONSUMER',
      scopeRef: 'settlement',
      cryptoSuite: 'RSA_AES',
      configured: false,
      masterKeyConfigured: true
    })
  })

  it('renders both configuration views and explains global key fallback', async () => {
    const wrapper = await mountPage()

    expect(wrapper.text()).toContain('使用方配置')
    expect(wrapper.text()).toContain('我方全局密钥')
    expect(wrapper.text()).toContain('结算平台')
    expect(wrapper.text()).toContain('使用全局密钥')
    expect(wrapper.get('[data-testid="add-consumer"]').attributes('type')).toBe('button')
    const optionLabels = wrapper.findAllComponents({ name: 'ElOption' })
      .map(option => option.props('label'))
    expect(optionLabels).toContain('国际算法（RSA / AES）')
    expect(optionLabels).toContain('国密算法（SM2 / SM4）')

    wrapper.unmount()
  })

  it('uses a full-width drawer on narrow screens', async () => {
    state.mobile = true
    const wrapper = await mountPage()

    await wrapper.get('[data-testid="add-consumer"]').trigger('click')
    expect(wrapper.getComponent({ name: 'ElDrawer' }).props('size')).toBe('100%')

    wrapper.unmount()
  })

  it('disables every consumer form control and public-key upload during a save', async () => {
    let resolve!: () => void
    interactionApi.updateInteractionConsumer.mockReturnValueOnce(new Promise<void>(done => { resolve = done }))
    const wrapper = await mountPage()
    const controller = consumerController(wrapper)
    await controller.openEditConsumer(consumer)
    await flushPromises()
    const saving = controller.submitConsumer()
    await flushPromises()
    const controls = Array.from(document.querySelectorAll<HTMLInputElement | HTMLTextAreaElement>(
      '.interaction-form input, .interaction-form textarea'
    ))
    const uploadButton = Array.from(document.querySelectorAll<HTMLButtonElement>('.interaction-form button'))
      .find(button => button.textContent?.includes('读取文件'))

    expect(controls.length).toBeGreaterThan(6)
    expect(controls.every(control => control.disabled)).toBe(true)
    expect(uploadButton?.disabled).toBe(true)
    expect(interactionApi.updateInteractionConsumer).toHaveBeenCalledWith('7', expect.objectContaining({
      consumerName: consumer.consumerName, consumerPublicKey: consumer.consumerPublicKey
    }))
    resolve()
    await saving
    expect(controller.consumerDrawerVisible.value).toBe(false)
    wrapper.unmount()
  })

  it('disables global-key deletion while another key write is pending', async () => {
    let resolve!: (value: { privateKeyPem: string }) => void
    interactionApi.generateInteractionKey.mockReturnValueOnce(new Promise(done => { resolve = done }))
    const wrapper = await mountPage()
    const controller = consumerController(wrapper)
    controller.activeTab.value = 'global-keys'
    const generating = controller.showGeneratedKey('GLOBAL', 'GLOBAL', 'RSA_AES')
    await flushPromises()
    const deleteButton = wrapper.findComponent({ name: 'InteractionGlobalKeysPanel' })
      .findAll('button').find(button => button.text() === '删除')

    expect(deleteButton).toBeDefined()
    expect(deleteButton!.attributes('disabled')).toBeDefined()
    resolve({ privateKeyPem: 'generated-private-key' })
    await generating
    wrapper.unmount()
  })

  it('keeps the latest consumer when edit details arrive out of order', async () => {
    const a = deferredConsumer()
    const b = deferredConsumer()
    interactionApi.fetchInteractionConsumer.mockImplementation((id: string) =>
      id === '7' ? a.promise : b.promise
    )
    const wrapper = await mountPage()
    const controller = consumerController(wrapper)
    const other = { ...consumer, id: '8', consumerCode: 'billing', consumerName: '账务平台' }

    const first = controller.openEditConsumer(consumer)
    const second = controller.openEditConsumer(other)
    b.resolve(other)
    await second
    a.resolve(consumer)
    await first

    expect(controller.consumerForm.consumerCode).toBe('billing')
    expect(controller.consumerForm.consumerName).toBe('账务平台')
    expect(controller.consumerDrawerVisible.value).toBe(true)
    await flushPromises()
    await controller.submitConsumer()
    expect(interactionApi.updateInteractionConsumer).toHaveBeenCalledWith('8', expect.objectContaining({
      consumerCode: 'billing',
      consumerName: '账务平台'
    }))
    wrapper.unmount()
  })

  it('ignores an old edit detail after opening the add form', async () => {
    const pending = deferredConsumer()
    interactionApi.fetchInteractionConsumer.mockReturnValue(pending.promise)
    const wrapper = await mountPage()
    const controller = consumerController(wrapper)

    const edit = controller.openEditConsumer(consumer)
    controller.openAddConsumer()
    pending.resolve(consumer)
    await edit

    expect(controller.consumerDrawerMode.value).toBe('add')
    expect(controller.consumerForm.consumerName).toBe('')
    expect(controller.consumerDrawerVisible.value).toBe(true)
    wrapper.unmount()
  })

  it('does not reopen a closed drawer when an old edit detail arrives', async () => {
    const pending = deferredConsumer()
    interactionApi.fetchInteractionConsumer.mockReturnValue(pending.promise)
    const wrapper = await mountPage()
    const controller = consumerController(wrapper)

    controller.openAddConsumer()
    const edit = controller.openEditConsumer(consumer)
    controller.consumerDrawerVisible.value = false
    pending.resolve(consumer)
    await edit

    expect(controller.consumerDrawerVisible.value).toBe(false)
    expect(controller.consumerForm.consumerName).toBe('')
    wrapper.unmount()
  })

  it('keeps the latest key status when requests arrive out of order', async () => {
    const slow = deferredKeyStatus()
    const fast = deferredKeyStatus()
    interactionApi.fetchInteractionKeyStatus.mockImplementation((params: { scopeRef: string }) =>
      params.scopeRef === 'settlement' ? slow.promise : fast.promise
    )
    const wrapper = await mountPage()
    const controller = consumerController(wrapper)
    const other = { ...consumer, id: '8', consumerCode: 'billing', consumerName: '账务平台' }

    const first = controller.openConsumerKey(consumer)
    const second = controller.openConsumerKey(other)
    fast.resolve({
      scopeType: 'CONSUMER',
      scopeRef: 'billing',
      cryptoSuite: 'RSA_AES',
      configured: true,
      masterKeyConfigured: true
    })
    await second
    slow.resolve({
      scopeType: 'CONSUMER',
      scopeRef: 'settlement',
      cryptoSuite: 'RSA_AES',
      configured: false,
      masterKeyConfigured: true
    })
    await first

    expect(controller.keyDialogTitle.value).toContain('账务平台')
    expect(controller.keyStatus.value?.scopeRef).toBe('billing')
    expect(controller.keyStatus.value?.configured).toBe(true)
    expect(controller.keyStatusLoading.value).toBe(false)
    wrapper.unmount()
  })

  it('rejects a second key generation while the first write is pending', async () => {
    let resolveFirst!: (value: {
      scopeType: 'GLOBAL'
      scopeRef: string
      cryptoSuite: 'RSA_AES'
      publicKeyPem: string
      privateKeyPem: string
      keyFingerprint: string
    }) => void
    const first = new Promise<{
      scopeType: 'GLOBAL'
      scopeRef: string
      cryptoSuite: 'RSA_AES'
      publicKeyPem: string
      privateKeyPem: string
      keyFingerprint: string
    }>(resolve => { resolveFirst = resolve })
    interactionApi.generateInteractionKey.mockReturnValueOnce(first)
    const wrapper = await mountPage()
    const controller = consumerController(wrapper)
    const generated = {
      scopeType: 'GLOBAL' as const,
      scopeRef: 'GLOBAL',
      cryptoSuite: 'RSA_AES' as const,
      publicKeyPem: 'public',
      privateKeyPem: 'private-a',
      keyFingerprint: 'fingerprint-a'
    }

    const firstRun = controller.showGeneratedKey('GLOBAL', 'GLOBAL', 'RSA_AES')
    const secondRun = controller.showGeneratedKey('GLOBAL', 'GLOBAL', 'RSA_AES')

    expect(interactionApi.generateInteractionKey).toHaveBeenCalledTimes(1)
    await expect(secondRun).resolves.toBe(false)
    resolveFirst(generated)
    await expect(firstRun).resolves.toBe(true)
    wrapper.unmount()
  })

  it('keeps the newest global key list when reads arrive out of order', async () => {
    const slow = deferredKeyList()
    const fast = deferredKeyList()
    const wrapper = await mountPage()
    const controller = consumerController(wrapper)
    let readCount = 0
    interactionApi.fetchGlobalInteractionKeys.mockImplementation(() => {
      readCount += 1
      return readCount === 1 ? slow.promise : fast.promise
    })
    const oldRead = controller.loadGlobalKeys()
    const newRead = controller.loadGlobalKeys()
    const newest = [{ ...globalKeys[0]!, keyFingerprint: 'NEW-B' }]
    const old = [{ ...globalKeys[0]!, keyFingerprint: 'OLD-A' }]

    fast.resolve(newest)
    await newRead
    expect(controller.globalKeys.value[0]!.keyFingerprint).toBe('NEW-B')
    expect(controller.globalKeyLoading.value).toBe(false)
    slow.resolve(old)
    await oldRead

    expect(controller.globalKeys.value[0]!.keyFingerprint).toBe('NEW-B')
    expect(controller.globalKeyLoading.value).toBe(false)
    wrapper.unmount()
  })

  it('rejects a public key file larger than the 64KB limit', async () => {
    const wrapper = await mountPage()
    const controller = consumerController(wrapper)
    controller.openAddConsumer()
    const warningSpy = vi.spyOn(ElMessage, 'warning')
      .mockImplementation((() => undefined) as unknown as typeof ElMessage.warning)
    const oversized = uploadFileWithText('x'.repeat(64 * 1024 + 1), () => Promise.resolve(''))

    await controller.readConsumerPublicKey(oversized)

    expect(warningSpy).toHaveBeenCalledTimes(1)
    expect(controller.consumerForm.consumerPublicKey).toBe('')
    warningSpy.mockRestore()
    wrapper.unmount()
  })

  it('reports a public key file read failure instead of failing silently', async () => {
    const wrapper = await mountPage()
    const controller = consumerController(wrapper)
    controller.openAddConsumer()
    const errorSpy = vi.spyOn(ElMessage, 'error')
      .mockImplementation((() => undefined) as unknown as typeof ElMessage.error)
    const broken = uploadFileWithText(
      '-----BEGIN PUBLIC KEY-----',
      () => Promise.reject(new Error('read failed'))
    )

    await controller.readConsumerPublicKey(broken)

    expect(errorSpy).toHaveBeenCalledTimes(1)
    expect(controller.consumerForm.consumerPublicKey).toBe('')
    errorSpy.mockRestore()
    wrapper.unmount()
  })

  it('fills the public key from a valid PEM file', async () => {
    const wrapper = await mountPage()
    const controller = consumerController(wrapper)
    controller.openAddConsumer()
    const pem = '-----BEGIN PUBLIC KEY-----\nMII\n-----END PUBLIC KEY-----'
    const valid = uploadFileWithText(pem, () => Promise.resolve(pem))

    await controller.readConsumerPublicKey(valid)

    expect(controller.consumerForm.consumerPublicKey).toBe(pem)
    wrapper.unmount()
  })

  it('clears the one-time private key after the user confirms it is saved', async () => {
    interactionApi.generateInteractionKey.mockResolvedValue({
      scopeType: 'GLOBAL',
      scopeRef: 'GLOBAL',
      cryptoSuite: 'RSA_AES',
      publicKeyPem: 'public',
      privateKeyPem: '-----BEGIN PRIVATE KEY-----\nonce-only\n-----END PRIVATE KEY-----',
      keyFingerprint: 'fingerprint'
    })
    const wrapper = await mountPage()
    const vm = wrapper.vm as unknown as {
      oneTimePrivateKey: string
      showGeneratedKey: (scopeType: 'GLOBAL', scopeRef: string, suite: 'RSA_AES') => Promise<void>
      confirmPrivateKeySaved: () => void
      hasOneTimePrivateKey: Readonly<{ value: boolean }>
    }

    await vm.showGeneratedKey('GLOBAL', 'GLOBAL', 'RSA_AES')
    expect(vm.oneTimePrivateKey).toContain('PRIVATE KEY')
    expect(computed(() => vm.oneTimePrivateKey.length > 0).value).toBe(true)

    vm.confirmPrivateKeySaved()
    expect(vm.oneTimePrivateKey).toBe('')

    wrapper.unmount()
  })

  it('deletes a consumer key so the consumer can fall back to the global key', async () => {
    interactionApi.fetchInteractionKeyStatus.mockResolvedValue({
      scopeType: 'CONSUMER',
      scopeRef: 'settlement',
      cryptoSuite: 'RSA_AES',
      configured: true,
      masterKeyConfigured: true,
      keyFingerprint: 'consumer-key-fingerprint',
      keyVersion: '100'
    })
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue(
      'confirm' as unknown as Awaited<ReturnType<typeof ElMessageBox.confirm>>
    )
    const wrapper = await mountPage()
    const consumerRow = wrapper.findAll('.el-table__row')
      .find(row => row.text().includes('settlement'))
    const keyButton = consumerRow?.findAll('button')
      .find(button => button.text() === '密钥')

    expect(consumerRow).toBeDefined()
    expect(keyButton).toBeDefined()
    await keyButton!.trigger('click')
    await flushPromises()

    const deleteButton = document.querySelector<HTMLButtonElement>(
      '[data-testid="delete-consumer-key"]'
    )
    expect(deleteButton).not.toBeNull()
    expect(deleteButton!.closest('.el-dialog')?.textContent).toContain('settlement')
    deleteButton!.click()
    await flushPromises()

    expect(interactionApi.deleteInteractionKey).toHaveBeenCalledWith({
      scopeType: 'CONSUMER',
      scopeRef: 'settlement',
      cryptoSuite: 'RSA_AES',
      expectedKeyVersion: '100'
    })

    wrapper.unmount()
  })

  it('disables the demo download while the consumer resolves no own key', async () => {
    interactionApi.fetchInteractionConsumers.mockResolvedValue({
      list: [{ ...consumer, allowedChainCodes: [], ownKeySource: 'MISSING' as const }],
      total: 1,
      current: 1,
      size: 10,
      pages: 1
    })
    const wrapper = await mountPage()
    const demoButton = wrapper.findAll('.el-table__row')
      .find(row => row.text().includes('settlement'))
      ?.findAll('button')
      .find(button => button.text().startsWith('Demo'))

    expect(demoButton).toBeDefined()
    expect(demoButton!.attributes('disabled')).toBeDefined()
    expect(demoButton!.attributes('title')).toBe('请先配置我方密钥后再下载 Demo')

    wrapper.unmount()
  })

  it('keeps the demo download available once an own key resolves', async () => {
    const wrapper = await mountPage()
    const demoButton = wrapper.findAll('.el-table__row')
      .find(row => row.text().includes('settlement'))
      ?.findAll('button')
      .find(button => button.text().startsWith('Demo'))

    expect(demoButton).toBeDefined()
    expect(demoButton!.attributes('disabled')).toBeUndefined()
    expect(demoButton!.attributes('title')).toBeUndefined()

    wrapper.unmount()
  })

  it('refuses a programmatic demo download when the own key is missing', async () => {
    const wrapper = await mountPage()
    const vm = wrapper.vm as unknown as {
      downloadDemo: (row: InteractionConsumerView, language: string) => Promise<void>
    }

    await vm.downloadDemo({ ...consumer, allowedChainCodes: [], ownKeySource: 'MISSING' as const }, 'java')
    expect(interactionApi.downloadInteractionDemo).not.toHaveBeenCalled()

    await vm.downloadDemo(consumer, 'java')
    expect(interactionApi.downloadInteractionDemo).toHaveBeenCalledWith('7', 'java', 'settlement')

    wrapper.unmount()
  })

  it('reloads the consumer list without success feedback when deletion fails', async () => {
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue(
      'confirm' as unknown as Awaited<ReturnType<typeof ElMessageBox.confirm>>
    )
    interactionApi.deleteInteractionConsumer.mockRejectedValueOnce(new Error('boom'))
    const successSpy = vi.spyOn(ElMessage, 'success')
      .mockImplementation((() => undefined) as unknown as typeof ElMessage.success)
    const wrapper = await mountPage()
    const callsBefore = interactionApi.fetchInteractionConsumers.mock.calls.length
    const controller = consumerController(wrapper)

    await controller.removeConsumer(consumer)
    await flushPromises()

    expect(interactionApi.deleteInteractionConsumer).toHaveBeenCalledWith('7')
    expect(interactionApi.fetchInteractionConsumers.mock.calls.length).toBeGreaterThan(callsBefore)
    expect(successSpy).not.toHaveBeenCalled()

    successSpy.mockRestore()
    wrapper.unmount()
  })

  it('keeps the list untouched and stays silent when the user cancels deletion', async () => {
    vi.spyOn(ElMessageBox, 'confirm').mockRejectedValue('cancel')
    const wrapper = await mountPage()
    const callsBefore = interactionApi.fetchInteractionConsumers.mock.calls.length
    const controller = consumerController(wrapper)

    await controller.removeConsumer(consumer)

    expect(interactionApi.deleteInteractionConsumer).not.toHaveBeenCalled()
    expect(interactionApi.fetchInteractionConsumers.mock.calls.length).toBe(callsBefore)

    wrapper.unmount()
  })
})
