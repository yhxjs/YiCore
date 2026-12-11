/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { flushPromises, mount } from '@vue/test-utils'
import { ElMessageBox, type FormInstance, type UploadFile } from 'element-plus'
import { defineComponent } from 'vue'
import { installTestSession } from '../../fixtures/session'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const api = vi.hoisted(() => ({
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
const leaveGuard = vi.hoisted(() => ({ handler: undefined as undefined | ((to: { meta: { public?: boolean } }) => unknown) }))
vi.mock('vue-router', () => ({ onBeforeRouteLeave: (handler: typeof leaveGuard.handler) => { leaveGuard.handler = handler } }))
const messages = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn(), warning: vi.fn() }))

vi.mock('@/api/engine/interaction-config', () => api)
vi.mock('element-plus', () => ({ ElMessage: messages, ElMessageBox: { confirm: vi.fn() } }))

import type { InteractionConsumerView, InteractionKeyStatusView } from '@/api/engine/interaction-config'
import { useInteractionConfig } from '@/views/engine/interaction/use-interaction-config'

function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason: Error) => void
  const promise = new Promise<T>((done, fail) => { resolve = done; reject = fail })
  return { promise, resolve, reject }
}

function consumer(id: string): InteractionConsumerView {
  return {
    id,
    revision: 0,
    consumerCode: id,
    consumerName: `Consumer ${id}`,
    cryptoSuite: 'RSA_AES',
    callbackOrigin: 'https://callback.example.com',
    environmentCode: 'production',
    consumerPublicKey: 'public-key',
    allowedChainCodes: [], ownKeySource: 'GLOBAL',
    enable: 1
  }
}

function mountConfig() {
  let controller!: ReturnType<typeof useInteractionConfig>
  const wrapper = mount(defineComponent({
    setup() {
      controller = useInteractionConfig()
      return () => null
    }
  }), { global: { plugins: [installTestSession(['interaction:read', 'interaction:manage'], { superAdmin: true })] } })
  const validate = vi.fn().mockResolvedValue(true)
  controller.consumerFormRef.value = { validate, clearValidate: vi.fn() } as unknown as FormInstance
  return { controller, validate, wrapper }
}

function publicKeyFile(read: () => Promise<string>, size = 1): UploadFile {
  const raw = Object.assign(new File(['x'.repeat(size)], 'public.pem'), { uid: 1, text: read })
  return { name: raw.name, status: 'ready', uid: raw.uid, raw }
}

const configuredKey: InteractionKeyStatusView = {
  scopeType: 'GLOBAL', scopeRef: 'GLOBAL', cryptoSuite: 'RSA_AES',
  configured: true, masterKeyConfigured: true, keyVersion: '100'
}

describe('interaction consumer save session', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    api.fetchInteractionConsumers.mockResolvedValue({ list: [], total: 0, current: 1, size: 10, pages: 0 })
    api.fetchGlobalInteractionKeys.mockResolvedValue([])
    api.fetchInteractionConsumer.mockImplementation(async (id: string) => consumer(id))
    api.createInteractionConsumer.mockResolvedValue(undefined)
    api.updateInteractionConsumer.mockResolvedValue(undefined)
  })

  it('submits the observed revision and clears it for a new consumer', async () => {
    api.fetchInteractionConsumer.mockResolvedValue({ ...consumer('A'), revision: 7 })
    const { controller, wrapper } = mountConfig()
    await controller.openEditConsumer(consumer('A'))
    await controller.submitConsumer()

    expect(api.updateInteractionConsumer).toHaveBeenCalledWith('A', expect.objectContaining({ revision: 7 }))
    controller.openAddConsumer()
    expect(controller.consumerForm.revision).toBeUndefined()
    wrapper.unmount()
  })

  it('generates against the displayed key version without refreshing it before the write', async () => {
    const observed = { ...configuredKey, keyVersion: '100' }
    api.fetchGlobalInteractionKeys.mockResolvedValue([observed])
    api.generateInteractionKey.mockResolvedValue({ privateKeyPem: 'private' })
    const { controller, wrapper } = mountConfig()
    await flushPromises()
    api.fetchGlobalInteractionKeys.mockResolvedValue([{ ...observed, keyVersion: '101' }])
    await controller.showGeneratedKey('GLOBAL', 'GLOBAL', 'RSA_AES')
    wrapper.unmount()

    expect(api.generateInteractionKey).toHaveBeenCalledWith(expect.objectContaining({ expectedKeyVersion: '100' }))
    expect(api.fetchGlobalInteractionKeys).toHaveBeenCalledTimes(1)
  })

  it('keeps the version observed when opening import even if the background list changes', async () => {
    api.importInteractionKey.mockResolvedValue({ privateKeyPem: 'private' })
    const { controller, wrapper } = mountConfig()
    await flushPromises()
    controller.openKeyImport({ ...configuredKey, keyVersion: '100' })
    controller.globalKeys.value = [{ ...configuredKey, keyVersion: '101' }]
    Object.assign(controller.keyImportForm, { publicKeyPem: 'public', privateKeyPem: 'private' })
    await controller.submitGlobalKeyImport()
    wrapper.unmount()

    expect(api.importInteractionKey).toHaveBeenCalledWith(expect.objectContaining({ expectedKeyVersion: '100' }))
    expect(api.fetchGlobalInteractionKeys).toHaveBeenCalledTimes(1)
  })

  it('deletes only the dedicated key version displayed before confirmation', async () => {
    api.fetchInteractionKeyStatus.mockResolvedValue({
      ...configuredKey, scopeType: 'CONSUMER', scopeRef: 'consumer-a', keyVersion: '100'
    })
    const { controller, wrapper } = mountConfig()
    await controller.openConsumerKey(consumer('consumer-a'))
    await controller.removeCurrentConsumerKey()
    wrapper.unmount()

    expect(api.deleteInteractionKey).toHaveBeenCalledWith(expect.objectContaining({ expectedKeyVersion: '100' }))
    expect(api.fetchInteractionKeyStatus).toHaveBeenCalledTimes(1)
  })

  it.each(['generate', 'import'] as const)('uses the displayed dedicated version for %s', async operation => {
    api.fetchInteractionKeyStatus.mockResolvedValue({
      ...configuredKey, scopeType: 'CONSUMER', scopeRef: 'consumer-a'
    })
    api.generateInteractionKey.mockResolvedValue({ privateKeyPem: 'private' })
    api.importInteractionKey.mockResolvedValue({ privateKeyPem: 'private' })
    const { controller, wrapper } = mountConfig()
    await controller.openConsumerKey(consumer('consumer-a'))
    Object.assign(controller.keyImportForm, { publicKeyPem: 'public', privateKeyPem: 'private' })
    if (operation === 'generate') await controller.generateCurrentConsumerKey()
    else await controller.submitKeyImport()
    wrapper.unmount()

    const mutation = operation === 'generate' ? api.generateInteractionKey : api.importInteractionKey
    expect(mutation).toHaveBeenCalledWith(expect.objectContaining({
      scopeType: 'CONSUMER', scopeRef: 'consumer-a', expectedKeyVersion: '100'
    }))
    expect(api.fetchInteractionKeyStatus).toHaveBeenCalledTimes(1)
  })

  it('captures the global version before waiting for delete confirmation', async () => {
    const confirmation = deferred<void>()
    vi.mocked(ElMessageBox.confirm).mockReturnValue(confirmation.promise as unknown as ReturnType<typeof ElMessageBox.confirm>)
    const { controller, wrapper } = mountConfig()
    const observed = { ...configuredKey }
    const deletion = controller.removeKey(observed)
    observed.keyVersion = '101'
    confirmation.resolve()
    await deletion
    wrapper.unmount()

    expect(api.deleteInteractionKey).toHaveBeenCalledWith(expect.objectContaining({ expectedKeyVersion: '100' }))
  })

  it('advances the list revision only after the enabled-state write succeeds', async () => {
    const { controller, wrapper } = mountConfig()
    const row = { ...consumer('A'), revision: 7 }
    await controller.changeConsumerEnabled(row, 0)
    expect(api.setInteractionConsumerEnabled).toHaveBeenCalledWith('A', 0, 7)
    expect(row).toMatchObject({ enable: 0, revision: 8 })
    api.setInteractionConsumerEnabled.mockRejectedValueOnce(new Error('conflict'))
    await controller.changeConsumerEnabled(row, 1)
    expect(row).toMatchObject({ enable: 0, revision: 8 })
    wrapper.unmount()
  })

  it.each(['add', 'edit'] as const)('keeps the newer %s drawer and draft after a late save', async mode => {
    const pending = deferred<void>()
    api.updateInteractionConsumer.mockReturnValueOnce(pending.promise)
    const { controller, wrapper } = mountConfig()
    await controller.openEditConsumer(consumer('A'))
    const saving = controller.submitConsumer()
    await flushPromises()
    controller.consumerDrawerVisible.value = false
    if (mode === 'add') controller.openAddConsumer()
    else await controller.openEditConsumer(consumer('B'))
    controller.consumerForm.consumerName = 'B draft'
    const draft = { ...controller.consumerForm }
    const listReads = api.fetchInteractionConsumers.mock.calls.length
    const loadingAfterSwitch = controller.consumerSubmitting.value
    pending.resolve()
    await saving
    controller.handleConsumerDrawerClosed()

    expect(controller.consumerDrawerVisible.value).toBe(true)
    expect(controller.consumerForm).toEqual(draft)
    expect(loadingAfterSwitch).toBe(false)
    expect(controller.consumerSubmitting.value).toBe(false)
    expect(messages.success).not.toHaveBeenCalled()
    expect(api.fetchInteractionConsumers).toHaveBeenCalledTimes(listReads + 1)
    wrapper.unmount()
  })

  it('refreshes the list after a sent save succeeds with its drawer already closed', async () => {
    const pending = deferred<void>()
    api.updateInteractionConsumer.mockReturnValueOnce(pending.promise)
    const { controller, wrapper } = mountConfig()
    await controller.openEditConsumer(consumer('A'))
    const saving = controller.submitConsumer()
    await flushPromises()
    controller.consumerDrawerVisible.value = false
    const updated = { ...consumer('A'), consumerName: 'Saved A' }
    api.fetchInteractionConsumers.mockResolvedValueOnce({ list: [updated], total: 1, current: 1, size: 10, pages: 1 })
    const listReads = api.fetchInteractionConsumers.mock.calls.length
    pending.resolve()
    await saving

    expect(api.fetchInteractionConsumers).toHaveBeenCalledTimes(listReads + 1)
    expect(controller.consumers.value).toEqual([updated])
    expect(controller.consumerDrawerVisible.value).toBe(false)
    expect(controller.consumerSubmitting.value).toBe(false)
    expect(messages.success).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it.each(['success', 'failure'] as const)('keeps B loading when the old save ends in %s', async outcome => {
    const older = deferred<void>()
    const newer = deferred<void>()
    api.updateInteractionConsumer.mockReturnValueOnce(older.promise).mockReturnValueOnce(newer.promise)
    const { controller, wrapper } = mountConfig()
    await controller.openEditConsumer(consumer('A'))
    const first = controller.submitConsumer()
    await flushPromises()
    await controller.openEditConsumer(consumer('B'))
    const second = controller.submitConsumer()
    await flushPromises()
    if (outcome === 'success') older.resolve()
    else older.reject(new Error('A failed'))
    await first

    expect(controller.consumerSubmitting.value).toBe(true)
    expect(controller.consumerDrawerVisible.value).toBe(true)
    expect(controller.consumerForm.consumerCode).toBe('B')
    expect(messages.success).not.toHaveBeenCalled()
    newer.resolve()
    await second
    expect(api.updateInteractionConsumer).toHaveBeenNthCalledWith(2, 'B', expect.objectContaining({ consumerCode: 'B' }))
    expect(controller.consumerSubmitting.value).toBe(false)
    expect(controller.consumerDrawerVisible.value).toBe(false)
    wrapper.unmount()
  })

  it.each(['close', 'add', 'edit'] as const)('discards validation after switching the session via %s', async action => {
    const validation = deferred<boolean>()
    const { controller, validate, wrapper } = mountConfig()
    await controller.openEditConsumer(consumer('A'))
    validate.mockReturnValueOnce(validation.promise)
    const saving = controller.submitConsumer()
    if (action === 'close') controller.consumerDrawerVisible.value = false
    if (action === 'add') controller.openAddConsumer()
    if (action === 'edit') await controller.openEditConsumer(consumer('B'))
    const draft = { ...controller.consumerForm }
    validation.resolve(true)
    await saving

    expect(api.updateInteractionConsumer).not.toHaveBeenCalled()
    expect(api.createInteractionConsumer).not.toHaveBeenCalled()
    expect(controller.consumerForm).toEqual(draft)
    expect(controller.consumerDrawerVisible.value).toBe(action !== 'close')
    expect(controller.consumerSubmitting.value).toBe(false)
    wrapper.unmount()
  })

  it('accepts only one submission during validation and saving', async () => {
    const validation = deferred<boolean>()
    const pending = deferred<void>()
    api.updateInteractionConsumer.mockReturnValue(pending.promise)
    const { controller, validate, wrapper } = mountConfig()
    await controller.openEditConsumer(consumer('A'))
    validate.mockReturnValue(validation.promise)
    const first = controller.submitConsumer()
    const duringValidation = controller.submitConsumer()
    const loadingDuringValidation = controller.consumerSubmitting.value
    validation.resolve(true)
    await flushPromises()
    const duringWrite = controller.submitConsumer()
    await flushPromises()
    pending.resolve()
    await Promise.all([first, duringValidation, duringWrite])

    expect(loadingDuringValidation).toBe(true)
    expect(validate).toHaveBeenCalledTimes(1)
    expect(api.updateInteractionConsumer).toHaveBeenCalledTimes(1)
    expect(controller.consumerDrawerVisible.value).toBe(false)
    expect(controller.consumerSubmitting.value).toBe(false)
    wrapper.unmount()
  })

  it('captures the create payload before awaiting validation', async () => {
    const validation = deferred<boolean>()
    const { controller, validate, wrapper } = mountConfig()
    controller.openAddConsumer()
    controller.consumerForm.consumerName = 'Submitted draft'
    const payload = { ...controller.consumerForm }
    validate.mockReturnValueOnce(validation.promise)
    const saving = controller.submitConsumer()
    controller.consumerForm.consumerName = 'Later draft'
    validation.resolve(true)
    await saving

    expect(api.createInteractionConsumer).toHaveBeenCalledWith(payload)
    expect(messages.success).toHaveBeenCalledWith('使用方已创建')
    expect(api.fetchInteractionConsumers).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it.each(['validation', 'save'] as const)('allows a retry after a current %s failure', async failure => {
    const { controller, validate, wrapper } = mountConfig()
    await controller.openEditConsumer(consumer('A'))
    if (failure === 'validation') validate.mockRejectedValueOnce(new Error('invalid'))
    else api.updateInteractionConsumer.mockRejectedValueOnce(new Error('save failed'))
    await controller.submitConsumer()
    expect(controller.consumerSubmitting.value).toBe(false)
    expect(controller.consumerDrawerVisible.value).toBe(true)
    expect(messages.success).not.toHaveBeenCalled()

    await controller.submitConsumer()
    expect(controller.consumerDrawerVisible.value).toBe(false)
    expect(controller.consumerSubmitting.value).toBe(false)
    expect(messages.success).toHaveBeenCalledWith('使用方配置已更新')
    wrapper.unmount()
  })

  it('does not apply a save completion after unmounting', async () => {
    const pending = deferred<void>()
    api.updateInteractionConsumer.mockReturnValueOnce(pending.promise)
    const { controller, wrapper } = mountConfig()
    await controller.openEditConsumer(consumer('A'))
    const saving = controller.submitConsumer()
    await flushPromises()
    const listReads = api.fetchInteractionConsumers.mock.calls.length
    wrapper.unmount()
    pending.resolve()
    await saving

    expect(messages.success).not.toHaveBeenCalled()
    expect(api.fetchInteractionConsumers).toHaveBeenCalledTimes(listReads)
  })

  it.each(['close', 'add', 'edit', 'unmount'] as const)('discards a public key read after %s', async action => {
    const pending = deferred<string>()
    const { controller, wrapper } = mountConfig()
    await controller.openEditConsumer(consumer('A'))
    const reading = controller.readConsumerPublicKey(publicKeyFile(() => pending.promise))
    if (action === 'close') controller.consumerDrawerVisible.value = false
    if (action === 'add') controller.openAddConsumer()
    if (action === 'edit') await controller.openEditConsumer(consumer('B'))
    if (action === 'unmount') wrapper.unmount()
    const draft = { ...controller.consumerForm }
    pending.resolve('stale-public-key')
    await reading

    expect(controller.consumerForm).toEqual(draft)
    expect(messages.error).not.toHaveBeenCalled()
    if (action !== 'unmount') wrapper.unmount()
  })

  it.each(['close', 'add', 'edit', 'unmount'] as const)('discards a public key read failure after %s', async action => {
    const pending = deferred<string>()
    const { controller, wrapper } = mountConfig()
    controller.openAddConsumer()
    const reading = controller.readConsumerPublicKey(publicKeyFile(() => pending.promise))
    if (action === 'close') controller.consumerDrawerVisible.value = false
    if (action === 'add') controller.openAddConsumer()
    if (action === 'edit') await controller.openEditConsumer(consumer('B'))
    if (action === 'unmount') wrapper.unmount()
    pending.reject(new Error('stale read failed'))
    await reading

    expect(messages.error).not.toHaveBeenCalled()
    if (action !== 'unmount') wrapper.unmount()
  })

  it.each(['success', 'failure'] as const)('keeps the latest public key when an older read ends in %s', async outcome => {
    const older = deferred<string>()
    const newer = deferred<string>()
    const { controller, wrapper } = mountConfig()
    controller.openAddConsumer()
    const first = controller.readConsumerPublicKey(publicKeyFile(() => older.promise))
    const second = controller.readConsumerPublicKey(publicKeyFile(() => newer.promise))
    newer.resolve('latest-public-key')
    await second
    if (outcome === 'success') older.resolve('stale-public-key')
    else older.reject(new Error('stale read failed'))
    await first

    expect(controller.consumerForm.consumerPublicKey).toBe('latest-public-key')
    expect(messages.error).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it.each(['empty', 'oversized'] as const)('invalidates an earlier public key read after an %s selection', async selection => {
    const pending = deferred<string>()
    const { controller, wrapper } = mountConfig()
    controller.openAddConsumer()
    controller.consumerForm.consumerPublicKey = 'draft-public-key'
    const reading = controller.readConsumerPublicKey(publicKeyFile(() => pending.promise))
    const read = vi.fn().mockResolvedValue('oversized-public-key')
    await controller.readConsumerPublicKey(selection === 'empty'
      ? { name: '', uid: 2, status: 'ready' }
      : publicKeyFile(read, 64 * 1024 + 1))
    pending.resolve('stale-public-key')
    await reading

    expect(controller.consumerForm.consumerPublicKey).toBe('draft-public-key')
    expect(read).not.toHaveBeenCalled()
    expect(messages.warning).toHaveBeenCalledTimes(selection === 'oversized' ? 1 : 0)
    expect(messages.error).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('accepts a current public key file at the size limit', async () => {
    const { controller, wrapper } = mountConfig()
    controller.openAddConsumer()
    await controller.readConsumerPublicKey(publicKeyFile(async () => 'current-public-key', 64 * 1024))

    expect(controller.consumerForm.consumerPublicKey).toBe('current-public-key')
    expect(messages.warning).not.toHaveBeenCalled()
    expect(messages.error).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('does not read a public key while its submitted form is being saved', async () => {
    const pending = deferred<void>()
    api.createInteractionConsumer.mockReturnValueOnce(pending.promise)
    const { controller, wrapper } = mountConfig()
    controller.openAddConsumer()
    controller.consumerForm.consumerPublicKey = 'submitted-key'
    const saving = controller.submitConsumer()
    await flushPromises()
    const read = vi.fn().mockResolvedValue('late-key')
    await controller.readConsumerPublicKey(publicKeyFile(read))

    expect(read).not.toHaveBeenCalled()
    expect(controller.consumerForm.consumerPublicKey).toBe('submitted-key')
    pending.resolve()
    await saving
    wrapper.unmount()
  })

  it('invalidates a public key read started before saving even if the save fails', async () => {
    const pendingRead = deferred<string>()
    const pendingSave = deferred<void>()
    api.createInteractionConsumer.mockReturnValueOnce(pendingSave.promise)
    const { controller, wrapper } = mountConfig()
    controller.openAddConsumer()
    controller.consumerForm.consumerPublicKey = 'submitted-key'
    const reading = controller.readConsumerPublicKey(publicKeyFile(() => pendingRead.promise))
    const saving = controller.submitConsumer()
    await flushPromises()
    pendingSave.reject(new Error('save failed'))
    await saving
    pendingRead.resolve('late-key')
    await reading

    expect(controller.consumerDrawerVisible.value).toBe(true)
    expect(controller.consumerForm.consumerPublicKey).toBe('submitted-key')
    wrapper.unmount()
  })

  it('reports a current public key read failure without replacing the draft', async () => {
    const { controller, wrapper } = mountConfig()
    controller.openAddConsumer()
    controller.consumerForm.consumerPublicKey = 'draft-public-key'
    await controller.readConsumerPublicKey(publicKeyFile(async () => { throw new Error('read failed') }))

    expect(controller.consumerForm.consumerPublicKey).toBe('draft-public-key')
    expect(messages.error).toHaveBeenCalledWith('公钥文件读取失败，请重新选择文件')
    wrapper.unmount()
  })

  it('blocks route exit and refresh while a generated private key has not been saved', async () => {
    const pending = deferred<{ privateKeyPem: string }>()
    api.generateInteractionKey.mockReturnValueOnce(pending.promise)
    const { controller, wrapper } = mountConfig()
    const generating = controller.showGeneratedKey('GLOBAL', 'GLOBAL', 'RSA_AES')
    const duringWrite = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(duringWrite)
    expect(duringWrite.defaultPrevented).toBe(true)
    expect(await leaveGuard.handler?.({ meta: {} })).toBe(false)

    pending.resolve({ privateKeyPem: 'synthetic-private-key' })
    await generating
    const unsaved = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(unsaved)
    expect(unsaved.defaultPrevented).toBe(true)
    expect(await leaveGuard.handler?.({ meta: {} })).toBe(false)
    expect(controller.oneTimePrivateKey.value).toBe('synthetic-private-key')

    await controller.confirmPrivateKeySaved()
    const saved = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(saved)
    expect(saved.defaultPrevented).toBe(false)
    expect(await leaveGuard.handler?.({ meta: {} })).toBe(true)
    expect(controller.oneTimePrivateKey.value).toBe('')
    wrapper.unmount()
  })

  it.each(['generate', 'import'] as const)('blocks global deletion during %s and until the private key is saved', async operation => {
    const pending = deferred<{ privateKeyPem: string }>()
    const { controller, wrapper } = mountConfig()
    api.generateInteractionKey.mockReturnValueOnce(pending.promise)
    api.importInteractionKey.mockReturnValueOnce(pending.promise)
    Object.assign(controller.keyImportForm, { publicKeyPem: 'public', privateKeyPem: 'private' })
    const writing = operation === 'generate'
      ? controller.showGeneratedKey('GLOBAL', 'GLOBAL', 'RSA_AES')
      : controller.submitGlobalKeyImport()
    await controller.removeKey(configuredKey)
    expect(api.deleteInteractionKey).not.toHaveBeenCalled()
    expect(controller.keyWriting.value).toBe(true)

    pending.resolve({ privateKeyPem: 'generated-private-key' })
    await writing
    await controller.removeKey(configuredKey)
    expect(api.deleteInteractionKey).not.toHaveBeenCalled()
    expect(ElMessageBox.confirm).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it.each(['success', 'failure'] as const)('blocks other key writes while deleting and releases its lock after %s', async outcome => {
    const pending = deferred<void>()
    api.deleteInteractionKey.mockReturnValueOnce(pending.promise)
    const { controller, wrapper } = mountConfig()
    const deleting = controller.removeKey(configuredKey)
    await flushPromises()
    const listReads = api.fetchGlobalInteractionKeys.mock.calls.length
    const generating = await controller.showGeneratedKey('GLOBAL', 'GLOBAL', 'RSA_AES')
    Object.assign(controller.keyImportForm, { publicKeyPem: 'public', privateKeyPem: 'private' })
    await controller.submitGlobalKeyImport()
    await controller.removeKey(configuredKey)

    expect(controller.keyWriting.value).toBe(true)
    expect(generating).toBe(false)
    expect(api.generateInteractionKey).not.toHaveBeenCalled()
    expect(api.importInteractionKey).not.toHaveBeenCalled()
    expect(api.deleteInteractionKey).toHaveBeenCalledTimes(1)
    if (outcome === 'success') pending.resolve()
    else pending.reject(new Error('delete failed'))
    await deleting
    expect(controller.keyWriting.value).toBe(false)
    expect(api.fetchGlobalInteractionKeys).toHaveBeenCalledTimes(listReads + 1)
    wrapper.unmount()
  })

  it.each(['pending', 'completed'] as const)('rechecks key ownership after confirmation when generation is %s', async state => {
    const confirmation = deferred<Awaited<ReturnType<typeof ElMessageBox.confirm>>>()
    const generation = deferred<{ privateKeyPem: string }>()
    vi.mocked(ElMessageBox.confirm).mockReturnValueOnce(confirmation.promise)
    api.generateInteractionKey.mockReturnValueOnce(generation.promise)
    const { controller, wrapper } = mountConfig()
    const deleting = controller.removeKey(configuredKey)
    const generating = controller.showGeneratedKey('GLOBAL', 'GLOBAL', 'RSA_AES')
    if (state === 'completed') {
      generation.resolve({ privateKeyPem: 'new-private-key' })
      await generating
    }
    confirmation.resolve('confirm' as Awaited<ReturnType<typeof ElMessageBox.confirm>>)
    await deleting

    expect(api.deleteInteractionKey).not.toHaveBeenCalled()
    expect(controller.keyWriting.value).toBe(state === 'pending')
    if (state === 'pending') {
      generation.resolve({ privateKeyPem: 'new-private-key' })
      await generating
    }
    wrapper.unmount()
  })

  it('does not restore a generated private key after unmounting', async () => {
    const pending = deferred<{ privateKeyPem: string }>()
    api.generateInteractionKey.mockReturnValueOnce(pending.promise)
    const { controller, wrapper } = mountConfig()
    const generating = controller.showGeneratedKey('GLOBAL', 'GLOBAL', 'RSA_AES')
    wrapper.unmount()
    pending.resolve({ privateKeyPem: 'late-private-key' })
    await generating
    expect(controller.oneTimePrivateKey.value).toBe('')
    expect(controller.privateKeyDialogVisible.value).toBe(false)
    const afterUnmount = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(afterUnmount)
    expect(afterUnmount.defaultPrevented).toBe(false)
  })

  it('releases navigation protection when key generation fails', async () => {
    api.generateInteractionKey.mockRejectedValueOnce(new Error('failed'))
    const { controller, wrapper } = mountConfig()
    await controller.showGeneratedKey('GLOBAL', 'GLOBAL', 'RSA_AES')
    expect(await leaveGuard.handler?.({ meta: {} })).toBe(true)
    const event = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(event)
    expect(event.defaultPrevented).toBe(false)
    wrapper.unmount()
  })

})
