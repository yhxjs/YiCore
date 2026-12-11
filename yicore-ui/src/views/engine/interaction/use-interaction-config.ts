/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { useUserStore } from '@/store/modules/user'
import { useMediaQuery } from '@vueuse/core'
import { ElMessage, ElMessageBox, type FormInstance, type UploadFile } from 'element-plus'
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'

import {
  createInteractionConsumer,
  deleteInteractionConsumer,
  deleteInteractionKey,
  downloadInteractionDemo,
  fetchGlobalInteractionKeys,
  fetchInteractionConsumer,
  fetchInteractionFlowChoices,
  fetchInteractionConsumers,
  fetchInteractionKeyStatus,
  generateInteractionKey,
  importInteractionKey,
  setInteractionConsumerEnabled,
  updateInteractionConsumer,
  type InteractionConsumerQuery,
  type InteractionConsumerRequest,
  type InteractionConsumerView,
  type InteractionCryptoSuite,
  type InteractionDemoLanguage,
  type InteractionKeyRequest,
  type InteractionKeyStatusView,
  type InteractionScopeType
} from '@/api/engine/interaction-config'
import { downloadBlob } from '@/utils/file/download'
import { useUnsavedChangesGuard } from '@/hooks/core/useUnsavedChangesGuard'
import {
  beginRequest,
  cancelRequest,
  createRequestOwner,
  ownsRequest,
  settleRequest
} from '@/utils/request-owner'
import {
  CONSUMER_PUBLIC_KEY_MAX_BYTES,
  consumerColumns,
  consumerRules,
  demoBlockedReason,
  demoLanguages,
  globalKeyColumns,
  keySourceLabel,
  shortFingerprint,
  suiteDescription,
  suiteLabel,
  suiteTagType
} from './interaction-config-presenters'

type ActiveTab = 'consumers' | 'global-keys' | 'gateways'
type ConsumerDrawerMode = 'add' | 'edit'

export function useInteractionConfig() {
  const user = useUserStore()
  const platformAdmin = computed(() => !!user.session?.superAdmin)
  const canManage = computed(() => user.hasPermission('interaction:manage'))
  const canDelegateFlows = computed(() => canManage.value && user.hasPermission('flow:execute'))
  const flowChoices = ref<Array<{ code: string; name: string }>>([])
  const flowChoicesLoading = ref(false)
  const flowChoiceError = ref('')
  let flowChoiceController: AbortController | undefined
  async function searchFlowChoices(search = '') {
    if (!canDelegateFlows.value) return
    flowChoiceController?.abort()
    const controller = new AbortController(); flowChoiceController = controller
    flowChoicesLoading.value = true; flowChoiceError.value = ''
    try {
      const rows = await fetchInteractionFlowChoices(search, controller.signal)
      if (!controller.signal.aborted) flowChoices.value = rows
    } catch {
      if (!controller.signal.aborted) flowChoiceError.value = '流程加载失败，请重新搜索'
    } finally {
      if (flowChoiceController === controller) flowChoicesLoading.value = false
    }
  }
  onBeforeUnmount(() => flowChoiceController?.abort())
  const isMobile = useMediaQuery('(max-width: 767px)')
  const drawerSize = computed(() => (isMobile.value ? '100%' : '640px'))
  const activeTab = ref<ActiveTab>('consumers')

  const query = reactive<InteractionConsumerQuery>({ current: 1, size: 10 })
  const consumers = ref<InteractionConsumerView[]>([])
  const consumerPage = reactive({ current: 1, size: 10, total: 0 })
  const consumerLoading = ref(false)
  const consumerError = ref<string | null>(null)
  const enablingConsumerId = ref<string | null>(null)
  let consumerController: AbortController | null = null

  const globalKeys = ref<InteractionKeyStatusView[]>([])
  const globalKeyLoading = ref(false)
  const globalKeyError = ref<string | null>(null)
  const globalKeyRequestOwner = createRequestOwner()
  const masterKeyUnavailable = computed(() =>
    globalKeys.value.some(key => !key.masterKeyConfigured)
  )

  const consumerDrawerVisible = ref(false)
  const consumerDrawerMode = ref<ConsumerDrawerMode>('add')
  const consumerSubmitting = ref(false)
  const consumerFormRef = ref<FormInstance>()
  const currentConsumerId = ref<string | null>(null)
  let consumerDrawerSession = 0
  let consumerPublicKeyReadGeneration = 0
  let unmounted = false
  const consumerForm = reactive<InteractionConsumerRequest>({
    consumerCode: '',
    consumerName: '',
    cryptoSuite: 'RSA_AES',
    callbackOrigin: '',
    environmentCode: 'production',
    consumerPublicKey: '',
    allowedChainCodes: [],
    enable: 1
  })

  watch(consumerDrawerVisible, visible => {
    if (!visible) invalidateConsumerDrawerSession()
  }, { flush: 'sync' })

  const keyDialogVisible = ref(false)
  const keyStatusLoading = ref(false)
  const keyWriting = ref(false)
  const keyStatus = ref<InteractionKeyStatusView | null>(null)
  let keyRequestGeneration = 0
  const keyConsumer = ref<InteractionConsumerView | null>(null)
  const keyImportVisible = ref(false)
  const keyImportForm = reactive({ publicKeyPem: '', privateKeyPem: '' })
  const keyImportDialogVisible = ref(false)
  const globalImportSuite = ref<InteractionCryptoSuite>('RSA_AES')
  const globalImportKeyVersion = ref<string>()

  const privateKeyDialogVisible = ref(false)
  const oneTimePrivateKey = ref('')
  const generatedKeyFileName = ref('yicore-private-key.pem')
  useUnsavedChangesGuard(
    () => keyWriting.value || !!oneTimePrivateKey.value,
    () => {
      ElMessage.warning(keyWriting.value
        ? '密钥操作尚未完成，请完成后再离开'
        : '请先保存私钥并点击“我已安全保存”后再离开')
      return false
    }
  )

  const keyDialogTitle = computed(() => `专属密钥 · ${keyConsumer.value?.consumerName || ''}`)
  const keyDialogSubtitle = computed(() =>
    `${suiteLabel(keyConsumer.value?.cryptoSuite)} · ${keyConsumer.value?.consumerCode || ''}`
  )
  const keyFallbackDescription = computed(() => {
    if (!keyConsumer.value) return '未配置'
    if (keyConsumer.value.ownKeySource === 'GLOBAL') return '使用全局密钥'
    return '无可用密钥'
  })

  async function loadConsumers() {
    consumerController?.abort()
    const controller = new AbortController()
    consumerController = controller
    consumerLoading.value = true
    consumerError.value = null
    try {
      const response = await fetchInteractionConsumers(
        {
          current: consumerPage.current,
          size: consumerPage.size,
          consumerCode: query.consumerCode?.trim() || undefined,
          consumerName: query.consumerName?.trim() || undefined,
          cryptoSuite: query.cryptoSuite || undefined,
          enable: query.enable
        },
        controller.signal
      )
      if (controller.signal.aborted) return
      consumers.value = response.list
      consumerPage.total = response.total
      consumerPage.current = response.current || consumerPage.current
      consumerPage.size = response.size || consumerPage.size
    } catch (error) {
      if (controller.signal.aborted) return
      consumers.value = []
      consumerPage.total = 0
      consumerError.value = error instanceof Error ? error.message : '使用方列表加载失败'
    } finally {
      if (consumerController === controller) {
        consumerController = null
        consumerLoading.value = false
      }
    }
  }

  async function loadGlobalKeys() {
    if (!platformAdmin.value) return
    const { sequence, controller } = beginRequest(globalKeyRequestOwner)
    globalKeyLoading.value = true
    globalKeyError.value = null
    try {
      const result = await fetchGlobalInteractionKeys(controller.signal)
      if (!ownsRequest(globalKeyRequestOwner, sequence, controller)) return
      globalKeys.value = result
    } catch (error) {
      if (!ownsRequest(globalKeyRequestOwner, sequence, controller)) return
      globalKeys.value = []
      globalKeyError.value = error instanceof Error ? error.message : '全局密钥状态加载失败'
    } finally {
      if (settleRequest(globalKeyRequestOwner, sequence, controller)) {
        globalKeyLoading.value = false
      }
    }
  }

  function searchConsumers() {
    consumerPage.current = 1
    void loadConsumers()
  }

  function resetConsumerQuery() {
    Object.assign(query, { consumerCode: undefined, consumerName: undefined, cryptoSuite: undefined, enable: undefined })
    searchConsumers()
  }

  function changeConsumerPage(current: number) {
    consumerPage.current = current
    void loadConsumers()
  }

  function changeConsumerSize(size: number) {
    consumerPage.current = 1
    consumerPage.size = size
    void loadConsumers()
  }

  function resetConsumerForm() {
    consumerFormRef.value?.clearValidate()
    currentConsumerId.value = null
    Object.assign(consumerForm, {
      revision: undefined,
      consumerCode: '',
      consumerName: '',
      cryptoSuite: 'RSA_AES',
      callbackOrigin: '',
      environmentCode: 'production',
      consumerPublicKey: '',
      allowedChainCodes: [],
      enable: 1
    })
  }

  function invalidateConsumerDrawerSession() {
    consumerDrawerSession++
    consumerSubmitting.value = false
  }

  function openAddConsumer() {
    invalidateConsumerDrawerSession()
    consumerDrawerMode.value = 'add'
    resetConsumerForm()
    consumerDrawerVisible.value = true
  }

  async function openEditConsumer(row: InteractionConsumerView) {
    invalidateConsumerDrawerSession()
    const session = consumerDrawerSession
    consumerDrawerMode.value = 'edit'
    try {
      const detail = await fetchInteractionConsumer(row.id)
      if (session !== consumerDrawerSession) return
      currentConsumerId.value = detail.id
      Object.assign(consumerForm, {
        revision: detail.revision,
        consumerCode: detail.consumerCode,
        consumerName: detail.consumerName,
        cryptoSuite: detail.cryptoSuite,
        callbackOrigin: detail.callbackOrigin,
        environmentCode: detail.environmentCode,
        consumerPublicKey: detail.consumerPublicKey,
        allowedChainCodes: [...detail.allowedChainCodes],
        enable: detail.enable
      })
      consumerDrawerVisible.value = true
    } catch {
      if (session === consumerDrawerSession) ElMessage.error('使用方详情加载失败')
    }
  }

  function handleConsumerDrawerClosed() {
    if (!consumerDrawerVisible.value) resetConsumerForm()
  }

  async function readConsumerPublicKey(uploadFile: UploadFile) {
    const session = consumerDrawerSession
    const generation = ++consumerPublicKeyReadGeneration
    const isCurrentRead = () => !unmounted && consumerDrawerVisible.value
      && !consumerSubmitting.value && session === consumerDrawerSession
      && generation === consumerPublicKeyReadGeneration
    if (!isCurrentRead() || !uploadFile.raw) return
    if (uploadFile.raw.size > CONSUMER_PUBLIC_KEY_MAX_BYTES) {
      ElMessage.warning('公钥文件超过 64KB 上限，请检查所选文件')
      return
    }
    try {
      const publicKey = await uploadFile.raw.text()
      if (isCurrentRead()) consumerForm.consumerPublicKey = publicKey
    } catch {
      // 读取失败不能静默丢弃，否则表单仍停留在旧公钥上
      if (isCurrentRead()) ElMessage.error('公钥文件读取失败，请重新选择文件')
    }
  }

  async function submitConsumer() {
    if (!consumerFormRef.value || !consumerDrawerVisible.value || consumerSubmitting.value) return
    const session = consumerDrawerSession
    const mode = consumerDrawerMode.value
    const consumerId = currentConsumerId.value
    const payload = { ...consumerForm }
    const isCurrentSave = () => session === consumerDrawerSession
    consumerSubmitting.value = true
    consumerPublicKeyReadGeneration++
    try {
      const valid = await consumerFormRef.value.validate().catch(() => false)
      if (!valid || !isCurrentSave()) return
      let successMessage = '使用方已创建'
      if (mode === 'edit' && consumerId != null) {
        await updateInteractionConsumer(consumerId, payload)
        successMessage = '使用方配置已更新'
      } else {
        await createInteractionConsumer(payload)
      }
      if (unmounted) return
      if (isCurrentSave()) {
        ElMessage.success(successMessage)
        consumerDrawerVisible.value = false
      }
      await loadConsumers()
    } catch {
      // 保存失败由 http 拦截器统一提示；保持抽屉打开便于修正后重试
    } finally {
      if (isCurrentSave()) consumerSubmitting.value = false
    }
  }

  async function changeConsumerEnabled(row: InteractionConsumerView, enable: 0 | 1) {
    enablingConsumerId.value = row.id
    try {
      await setInteractionConsumerEnabled(row.id, enable, row.revision)
      row.enable = enable
      row.revision += 1
      ElMessage.success(enable === 1 ? '使用方已启用' : '使用方已停用')
    } catch {
      // 启停失败由拦截器统一提示；row.enable 保持原值，避免乐观更新误导用户
    } finally {
      enablingConsumerId.value = null
    }
  }

  async function removeConsumer(row: InteractionConsumerView) {
    try {
      await ElMessageBox.confirm(
        `删除后编码不可复用，且专属密钥会一并删除，确认删除「${row.consumerName}」吗？`,
        '删除使用方',
        { type: 'warning', confirmButtonText: '删除', confirmButtonClass: 'el-button--danger' }
      )
      await deleteInteractionConsumer(row.id)
      ElMessage.success('使用方已删除')
      await loadConsumers()
    } catch (error) {
      if (error === 'cancel' || error === 'close') return
      await loadConsumers()
    }
  }

  async function openConsumerKey(row: InteractionConsumerView) {
    const requestGeneration = ++keyRequestGeneration
    keyConsumer.value = row
    keyDialogVisible.value = true
    keyStatusLoading.value = true
    try {
      const status = await fetchInteractionKeyStatus({
        scopeType: 'CONSUMER',
        scopeRef: row.consumerCode,
        cryptoSuite: row.cryptoSuite
      })
      if (requestGeneration !== keyRequestGeneration) return
      keyStatus.value = status
    } catch {
      if (requestGeneration !== keyRequestGeneration) return
      // 加载失败由拦截器统一提示；清空状态避免展示上一位使用方的旧密钥
      keyStatus.value = null
    } finally {
      if (requestGeneration === keyRequestGeneration) {
        keyStatusLoading.value = false
      }
    }
  }

  function resetKeyDialog() {
    keyRequestGeneration++
    keyConsumer.value = null
    keyStatus.value = null
    keyImportVisible.value = false
    resetImportFields()
  }

  function resetImportFields() {
    keyImportForm.publicKeyPem = ''
    keyImportForm.privateKeyPem = ''
  }

  async function generateCurrentConsumerKey() {
    if (!keyConsumer.value || keyStatusLoading.value || !keyStatus.value) return
    const generated = await showGeneratedKey('CONSUMER', keyConsumer.value.consumerCode, keyConsumer.value.cryptoSuite)
    if (!generated) return
    keyDialogVisible.value = false
  }

  async function removeCurrentConsumerKey() {
    if (!keyConsumer.value || !keyStatus.value?.configured) return
    const { consumerCode, cryptoSuite } = keyConsumer.value
    const expectedKeyVersion = keyStatus.value.keyVersion
    try {
      await ElMessageBox.confirm(
        '删除后将按当前算法套件使用全局密钥；若全局密钥未配置，Webhook 将不可用。确认继续吗？',
        '删除专属密钥',
        { type: 'warning', confirmButtonText: '删除', confirmButtonClass: 'el-button--danger' }
      )
      keyWriting.value = true
      await deleteInteractionKey({
        scopeType: 'CONSUMER',
        scopeRef: consumerCode,
        cryptoSuite,
        expectedKeyVersion
      })
      keyDialogVisible.value = false
      ElMessage.success('专属密钥已删除，将按算法套件回退全局密钥')
      await loadConsumers()
    } catch (error) {
      if (error === 'cancel' || error === 'close') return
      await loadConsumers()
    } finally {
      keyWriting.value = false
    }
  }

  async function showGeneratedKey(
    scopeType: InteractionScopeType,
    scopeRef: string,
    suite: InteractionCryptoSuite
  ): Promise<boolean> {
    if (unmounted || keyWriting.value || oneTimePrivateKey.value) return false
    const observed = scopeType === 'GLOBAL'
      ? globalKeys.value.find(key => key.cryptoSuite === suite)
      : keyStatus.value
    const expectedKeyVersion = observed?.keyVersion
    keyWriting.value = true
    try {
      const generated = await generateInteractionKey({ scopeType, scopeRef, cryptoSuite: suite, expectedKeyVersion })
      if (unmounted) return false
      oneTimePrivateKey.value = generated.privateKeyPem
      generatedKeyFileName.value = `yicore-${scopeType.toLowerCase()}-${scopeRef.toLowerCase()}-${suite.toLowerCase()}-private.pem`
      privateKeyDialogVisible.value = true
      return true
    } catch {
      return false
    } finally {
      keyWriting.value = false
    }
  }

  async function submitKeyImport() {
    if (keyStatusLoading.value || !keyStatus.value) return
    if (!keyConsumer.value || !keyImportForm.publicKeyPem.trim() || !keyImportForm.privateKeyPem.trim()) {
      ElMessage.warning('请同时填写公钥和私钥')
      return
    }
    try {
      await importKey({
        scopeType: 'CONSUMER',
        scopeRef: keyConsumer.value.consumerCode,
        cryptoSuite: keyConsumer.value.cryptoSuite,
        expectedKeyVersion: keyStatus.value.keyVersion,
        ...keyImportForm
      })
      keyDialogVisible.value = false
    } catch {
      // 导入失败由拦截器统一提示；保持弹窗打开便于修正输入
    }
  }

  function openKeyImport(row: InteractionKeyStatusView) {
    globalImportSuite.value = row.cryptoSuite
    globalImportKeyVersion.value = row.keyVersion
    resetImportFields()
    keyImportDialogVisible.value = true
  }

  function resetGlobalImport() {
    resetImportFields()
    globalImportKeyVersion.value = undefined
  }

  async function submitGlobalKeyImport() {
    if (!keyImportForm.publicKeyPem.trim() || !keyImportForm.privateKeyPem.trim()) {
      ElMessage.warning('请同时填写公钥和私钥')
      return
    }
    try {
      await importKey({
        scopeType: 'GLOBAL',
        scopeRef: 'GLOBAL',
        cryptoSuite: globalImportSuite.value,
        expectedKeyVersion: globalImportKeyVersion.value,
        ...keyImportForm
      })
      keyImportDialogVisible.value = false
    } catch {
      // 导入失败由拦截器统一提示；保持弹窗打开便于修正输入
    }
  }

  async function importKey(requestData: InteractionKeyRequest) {
    if (unmounted || keyWriting.value || oneTimePrivateKey.value) return
    keyWriting.value = true
    try {
      const imported = await importInteractionKey(requestData)
      if (unmounted) return
      oneTimePrivateKey.value = imported.privateKeyPem
      const scopeRef = requestData.scopeRef || 'GLOBAL'
      generatedKeyFileName.value = `yicore-${requestData.scopeType.toLowerCase()}-${scopeRef.toLowerCase()}-${requestData.cryptoSuite.toLowerCase()}-private.pem`
      privateKeyDialogVisible.value = true
      resetImportFields()
    } finally {
      keyWriting.value = false
    }
  }

  async function removeKey(row: InteractionKeyStatusView) {
    if (unmounted || keyWriting.value || oneTimePrivateKey.value) return
    const expectedKeyVersion = row.keyVersion
    let ownsWrite = false
    try {
      await ElMessageBox.confirm('删除后使用该密钥的 Webhook 将无法解密，确认继续吗？', '删除我方密钥', {
        type: 'warning',
        confirmButtonText: '删除',
        confirmButtonClass: 'el-button--danger'
      })
      if (unmounted || keyWriting.value || oneTimePrivateKey.value) return
      keyWriting.value = true
      ownsWrite = true
      await deleteInteractionKey({
        scopeType: row.scopeType,
        scopeRef: row.scopeRef,
        cryptoSuite: row.cryptoSuite,
        expectedKeyVersion
      })
      if (unmounted) return
      ElMessage.success('密钥已删除')
      await loadGlobalKeys()
      await loadConsumers()
    } catch (error) {
      if (error === 'cancel' || error === 'close' || unmounted) return
      await loadGlobalKeys()
      await loadConsumers()
    } finally {
      if (ownsWrite) keyWriting.value = false
    }
  }

  function downloadPublicKey(row: InteractionKeyStatusView) {
    if (!row.publicKeyPem) return
    downloadBlob(
      new Blob([row.publicKeyPem], { type: 'application/x-pem-file' }),
      `yicore-global-${row.cryptoSuite.toLowerCase()}-public.pem`
    )
  }

  async function downloadDemo(row: InteractionConsumerView, language: unknown) {
    if (!demoLanguages.some(item => item.value === language)) return
    const blocked = demoBlockedReason(row)
    if (blocked) {
      ElMessage.warning(blocked)
      return
    }
    try {
      await downloadInteractionDemo(row.id, language as InteractionDemoLanguage, row.consumerCode)
      ElMessage.success(`${demoLanguages.find(item => item.value === language)?.label} Demo 已下载`)
    } catch {
      // 下载失败由拦截器统一提示
    }
  }

  async function copyPrivateKey() {
    if (!oneTimePrivateKey.value) return
    try {
      await navigator.clipboard.writeText(oneTimePrivateKey.value)
      ElMessage.success('私钥已复制')
    } catch {
      ElMessage.error('复制失败，请手动选择私钥内容')
    }
  }

  function downloadPrivateKey() {
    if (!oneTimePrivateKey.value) return
    downloadBlob(
      new Blob([oneTimePrivateKey.value], { type: 'application/x-pem-file' }),
      generatedKeyFileName.value
    )
  }

  function blockPrivateKeyClose(done: () => void) {
    if (!oneTimePrivateKey.value) done()
  }

  async function confirmPrivateKeySaved() {
    clearOneTimePrivateKey()
    privateKeyDialogVisible.value = false
    await Promise.all([loadGlobalKeys(), loadConsumers()])
  }

  function clearOneTimePrivateKey() {
    oneTimePrivateKey.value = ''
    generatedKeyFileName.value = 'yicore-private-key.pem'
  }

  function handleTabChange(tab: string | number) {
    if (tab === 'global-keys') void loadGlobalKeys()
  }

  onMounted(() => {
    void Promise.all([loadConsumers(), loadGlobalKeys()])
  })

  onBeforeUnmount(() => {
    unmounted = true
    invalidateConsumerDrawerSession()
    consumerController?.abort()
    cancelRequest(globalKeyRequestOwner)
    clearOneTimePrivateKey()
    resetImportFields()
    privateKeyDialogVisible.value = false
  })

  return {
    canDelegateFlows, flowChoices, flowChoicesLoading, flowChoiceError, searchFlowChoices,
    canManage,
    activeTab,
    handleTabChange,
    drawerSize,
    query,
    consumers,
    consumerPage,
    consumerLoading,
    consumerError,
    enablingConsumerId,
    consumerColumns,
    searchConsumers,
    resetConsumerQuery,
    changeConsumerPage,
    changeConsumerSize,
    loadConsumers,
    openAddConsumer,
    openEditConsumer,
    changeConsumerEnabled,
    removeConsumer,
    openConsumerKey,
    consumerDrawerVisible,
    consumerDrawerMode,
    consumerSubmitting,
    consumerFormRef,
    consumerForm,
    consumerRules,
    resetConsumerForm,
    handleConsumerDrawerClosed,
    readConsumerPublicKey,
    submitConsumer,
    demoLanguages,
    demoBlockedReason,
    downloadDemo,
    platformAdmin,
    globalKeys,
    globalKeyLoading,
    globalKeyError,
    masterKeyUnavailable,
    globalKeyColumns,
    loadGlobalKeys,
    showGeneratedKey,
    openKeyImport,
    downloadPublicKey,
    removeKey,
    keyDialogVisible,
    keyStatusLoading,
    keyWriting,
    keyStatus,
    keyImportVisible,
    keyImportForm,
    keyDialogTitle,
    keyDialogSubtitle,
    keyFallbackDescription,
    resetKeyDialog,
    submitKeyImport,
    removeCurrentConsumerKey,
    generateCurrentConsumerKey,
    keyImportDialogVisible,
    globalImportSuite,
    resetGlobalImport,
    submitGlobalKeyImport,
    privateKeyDialogVisible,
    oneTimePrivateKey,
    blockPrivateKeyClose,
    copyPrivateKey,
    downloadPrivateKey,
    confirmPrivateKeySaved,
    suiteLabel,
    suiteDescription,
    suiteTagType,
    keySourceLabel,
    shortFingerprint,
  }
}

export type InteractionConfigController = ReturnType<typeof useInteractionConfig>
