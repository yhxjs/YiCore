/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import type { FormInstance, FormRules } from 'element-plus'
import { ElMessage, ElMessageBox } from 'element-plus'
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import { useResourcePermission } from '@/hooks/core/useResourcePermission'
import { useUnsavedChangesGuard } from '@/hooks/core/useUnsavedChangesGuard'

import {
  fetchAddScript,
  fetchPublishScript,
  fetchScriptById,
  fetchUpdateScript,
  fetchValidateScript,
  type YcScriptDTO,
  type YcScriptVO
} from '@/api/engine/script'
import { getPublishStatusMeta, getScriptWorkflowState } from './script-status'

export interface ScriptWorkbenchProps {
  mode: 'add' | 'edit'
  scriptData?: YcScriptVO
}

export interface ScriptWorkbenchEmit {
  (event: 'close'): void
  (event: 'success'): void
}

export function useScriptWorkbench(
  props: ScriptWorkbenchProps,
  emit: ScriptWorkbenchEmit
) {
  type ScriptForm = YcScriptDTO & YcScriptVO

  const { can } = useResourcePermission()
  const permissions = ref<string[]>(props.scriptData?.permissions ?? [])
  const canEdit = computed(() => can('script:edit', props.mode === 'add' ? undefined : { permissions: permissions.value }))
  const canPublish = computed(() => can('script:publish', { permissions: permissions.value }))
  const workbenchRef = ref<HTMLElement>()
  const formRef = ref<FormInstance>()
  const editorRef = ref<HTMLTextAreaElement>()
  const gutterRef = ref<HTMLElement>()
  const initialLoading = ref(false)
  const submitting = ref(false)
  const validating = ref(false)
  const publishing = ref(false)
  const captureEditorTab = ref(true)
  const baseline = ref('')

  const form = reactive<ScriptForm>({
    id: undefined,
    scriptCode: '',
    scriptName: '',
    language: 'groovy',
    scriptData: '',
    sourceHash: undefined,
    draftVersionNo: undefined,
    publishedVersionNo: undefined,
    publishStatus: undefined,
    enable: 1,
    version: undefined,
    updateBy: undefined,
    updateTime: undefined
  })

  const rules: FormRules = {
    scriptCode: [{ required: true, message: '请输入脚本 Code', trigger: 'blur' }],
    language: [{ required: true, message: '请选择脚本语言', trigger: 'change' }],
    scriptData: [{ required: true, message: '请输入脚本正文', trigger: 'blur' }]
  }

  const editableSnapshot = () => JSON.stringify({
    scriptCode: form.scriptCode,
    scriptName: form.scriptName,
    language: form.language,
    scriptData: form.scriptData,
    enable: form.enable
  })

  const dirty = computed(() => baseline.value !== '' && editableSnapshot() !== baseline.value)
  const busy = computed(
    () => initialLoading.value || submitting.value || validating.value || publishing.value
  )
  const editingLocked = computed(() => !canEdit.value || props.mode === 'add' && submitting.value)
  const isJs = computed(() => form.language === 'js')
  const languageLabel = computed(() => (isJs.value ? 'JavaScript' : 'Groovy'))
  const languageMark = computed(() => (isJs.value ? 'JS' : 'GR'))
  const fileName = computed(() => {
    const code = form.scriptCode.trim() || 'untitled'
    return `${code}.${isJs.value ? 'js' : 'groovy'}`
  })
  const workspaceTitle = computed(() => {
    if (props.mode === 'add') return '新增脚本'
    return form.scriptName?.trim() || form.scriptCode?.trim() || '编辑脚本'
  })
  const publishMeta = computed(() => getPublishStatusMeta(form.publishStatus))
  const updateSummary = computed(() => {
    if (!form.updateTime) return '尚未记录更新时间'
    return `${form.updateBy || '未知用户'} 更新于 ${form.updateTime}`
  })
  const lineNumbers = computed(() => {
    const count = Math.max(1, form.scriptData.split('\n').length)
    return Array.from({ length: count }, (_, index) => index + 1).join('\n')
  })
  const editorMetrics = computed(() => ({
    lines: Math.max(1, form.scriptData.split('\n').length),
    characters: form.scriptData.length
  }))
  const workflow = computed(() => getScriptWorkflowState({
    mode: props.mode,
    dirty: dirty.value,
    id: form.id,
    draftVersionNo: form.draftVersionNo,
    publishedVersionNo: form.publishedVersionNo,
    sourceHash: form.sourceHash,
    publishStatus: form.publishStatus
  }))

  const flowSteps = [
    { key: 'saved', label: '已保存' },
    { key: 'validated', label: '已校验' },
    { key: 'published', label: '已发布' }
  ]

  const saveStateText = computed(() => {
    if (dirty.value) return '有未保存修改'
    if (form.publishStatus === 'VALIDATE_FAILED') return '最近一次校验未通过'
    if (workflow.value.stage === 'validated') return '脚本校验已通过'
    if (workflow.value.stage === 'published') return '当前版本已发布'
    return '所有修改已保存'
  })
  const saveStateTone = computed(() => {
    if (dirty.value) return 'warning'
    if (form.publishStatus === 'VALIDATE_FAILED') return 'danger'
    return 'success'
  })

  const scriptPlaceholder = computed(() =>
    isJs.value
      ? 'return { total: Number(input.amount ?? 0) * 2 };'
      : 'return [total: (input.amount ?: 0) * 2]'
  )
  const sampleCode = computed(() => {
    if (isJs.value) {
      return [
        'const amount = Number(input.amount ?? 0);',
        'const freight = amount < 99 ? 12 : 0;',
        'return { freight, payAmount: amount + freight };'
      ].join('\n')
    }
    return [
      'def amount = (input.amount ?: 0) as BigDecimal',
      'def freight = amount < 99 ? new BigDecimal("12") : BigDecimal.ZERO',
      'return [freight: freight, payAmount: amount + freight]'
    ].join('\n')
  })
  const helpLines = computed(() => [
    '通过只读 input 对象读取参数',
    isJs.value ? '使用 input.amount 读取字段' : '使用 input.amount 或 input["amount"] 读取字段',
    '使用 return 返回标量、列表或 JSON 对象',
    '脚本不共享全局状态，源码中不要包含凭证'
  ])

  function applyServerMetadata(script?: YcScriptVO) {
    permissions.value = script?.permissions ?? []
    Object.assign(form, {
      id: script?.id,
      sourceHash: script?.sourceHash,
      draftVersionNo: script?.draftVersionNo,
      publishedVersionNo: script?.publishedVersionNo,
      publishStatus: script?.publishStatus,
      version: script?.version,
      updateBy: script?.updateBy,
      updateTime: script?.updateTime
    })
  }

  function applyScript(script?: YcScriptVO) {
    Object.assign(form, {
      scriptCode: script?.scriptCode || '',
      scriptName: script?.scriptName || '',
      language: script?.language || 'groovy',
      scriptData: script?.scriptData || '',
      enable: script?.enable ?? 1
    })
    applyServerMetadata(script)
    baseline.value = editableSnapshot()
  }

  async function loadScriptDetail(showLoading = true, requestedSnapshot?: string) {
    if (form.id == null) return
    if (showLoading) initialLoading.value = true
    try {
      const detail = await fetchScriptById(form.id)
      const localChanged = requestedSnapshot != null
        && editableSnapshot() !== requestedSnapshot
      if (localChanged) {
        applyServerMetadata(detail)
        baseline.value = requestedSnapshot
      } else {
        applyScript(detail)
      }
      if (showLoading) {
        await nextTick()
        focusEditorAtStart()
      }
    } finally {
      if (showLoading) initialLoading.value = false
    }
  }

  async function initialize() {
    applyScript(props.mode === 'edit' ? props.scriptData : undefined)
    await nextTick()
    if (props.mode === 'edit' && props.scriptData?.id != null) {
      await loadScriptDetail()
      return
    }
    focusEditorAtStart()
  }

  function focusEditorAtStart() {
    const editor = editorRef.value
    if (!editor) return
    editor.focus({ preventScroll: true })
    editor.setSelectionRange(0, 0)
    editor.scrollTop = 0
    editor.scrollLeft = 0
    if (gutterRef.value) gutterRef.value.scrollTop = 0
  }

  function flowStepClass(index: number) {
    const stage = workflow.value.stage
    const failed = form.publishStatus === 'VALIDATE_FAILED' && index === 1
    const doneThrough = stage === 'published' ? 2 : stage === 'validated' ? 1 : stage === 'saved' ? 0 : -1
    return {
      isDone: index <= doneThrough && !failed,
      isCurrent: index === doneThrough + 1 || failed,
      isFailed: failed
    }
  }

  function syncEditorScroll() {
    if (!editorRef.value || !gutterRef.value) return
    gutterRef.value.scrollTop = editorRef.value.scrollTop
  }

  function enableEditorTabCapture() {
    captureEditorTab.value = true
  }

  async function handleEditorKeydown(event: KeyboardEvent) {
    if (event.key === 'Escape') {
      captureEditorTab.value = false
      return
    }
    if (editingLocked.value) return
    if (event.key !== 'Tab' || event.shiftKey || !captureEditorTab.value) return
    event.preventDefault()
    const target = event.currentTarget as HTMLTextAreaElement
    const start = target.selectionStart
    const end = target.selectionEnd
    form.scriptData = `${form.scriptData.slice(0, start)}  ${form.scriptData.slice(end)}`
    await nextTick()
    target.setSelectionRange(start + 2, start + 2)
  }

  function handleWorkbenchKeydown(event: KeyboardEvent) {
    if (!(event.ctrlKey || event.metaKey) || event.key.toLowerCase() !== 's') return
    event.preventDefault()
    if (dirty.value && !busy.value) void handleSubmit()
  }

  async function insertSample() {
    if (editingLocked.value) return
    form.scriptData = sampleCode.value
    await nextTick()
    editorRef.value?.focus()
  }

  async function validateForm() {
    if (!formRef.value) return false
    try {
      await formRef.value.validate()
      return true
    } catch {
      return false
    }
  }

  async function handleSubmit() {
    if (!canEdit.value) return
    if (busy.value || !dirty.value || !(await validateForm())) return
    const requestedSnapshot = editableSnapshot()
    submitting.value = true
    try {
      if (props.mode === 'add') {
        await fetchAddScript({
          scriptCode: form.scriptCode,
          scriptName: form.scriptName,
          language: form.language,
          scriptData: form.scriptData,
          enable: form.enable
        })
        ElMessage.success('脚本创建成功')
        emit('success')
        emit('close')
        return
      }

      await fetchUpdateScript({
        id: form.id,
        scriptCode: form.scriptCode,
        scriptName: form.scriptName,
        language: form.language,
        scriptData: form.scriptData,
        enable: form.enable,
        version: form.version
      })
      await loadScriptDetail(false, requestedSnapshot)
      ElMessage.success('草稿已保存')
      emit('success')
    } finally {
      submitting.value = false
    }
  }

  async function handleValidate() {
    if (!canEdit.value) return
    if (busy.value || workflow.value.validateBlockReason) return
    const id = form.id
    const versionNo = form.draftVersionNo
    const sourceHash = form.sourceHash
    if (id == null || versionNo == null || !sourceHash) return
    const requestedSnapshot = editableSnapshot()
    validating.value = true
    try {
      const receipt = await fetchValidateScript({
        id,
        versionNo,
        sourceHash
      })
      await loadScriptDetail(false, requestedSnapshot)
      if (!receipt.success) {
        const message = receipt.message || '脚本校验未通过'
        ElMessage.error(receipt.errorCode ? `[${receipt.errorCode}] ${message}` : message)
        return
      }
      ElMessage.success('脚本校验通过')
      emit('success')
    } finally {
      validating.value = false
    }
  }

  async function handlePublish() {
    if (!canPublish.value) return
    if (busy.value || workflow.value.publishBlockReason) return
    const id = form.id
    const versionNo = form.draftVersionNo
    const sourceHash = form.sourceHash
    if (id == null || versionNo == null || !sourceHash) return
    try {
      await ElMessageBox.confirm(
        `确认发布脚本「${workspaceTitle.value}」的草稿 v${form.draftVersionNo} 吗？`,
        '发布版本',
        {
          confirmButtonText: '确认发布',
          cancelButtonText: '取消',
          type: 'warning'
        }
      )
    } catch {
      return
    }

    publishing.value = true
    const requestedSnapshot = editableSnapshot()
    try {
      await fetchPublishScript({
        id,
        versionNo,
        sourceHash
      })
      await loadScriptDetail(false, requestedSnapshot)
      ElMessage.success('脚本版本已发布')
      emit('success')
    } finally {
      publishing.value = false
    }
  }

  async function confirmDiscardIfNeeded(message: string) {
    if (!dirty.value) return true
    try {
      await ElMessageBox.confirm(
        message,
        '放弃修改',
        {
          confirmButtonText: '放弃修改',
          cancelButtonText: '继续编辑',
          type: 'warning'
        }
      )
      return true
    } catch {
      editorRef.value?.focus()
      return false
    }
  }

  const requestLeave = useUnsavedChangesGuard(() => dirty.value || busy.value, () =>
    busy.value ? false : confirmDiscardIfNeeded('当前脚本有未保存修改，确认离开吗？')
  )
  async function requestClose() {
    if (await requestLeave(() => busy.value ? false : confirmDiscardIfNeeded('当前脚本有未保存修改，确认返回列表吗？'))) emit('close')
  }

  onMounted(() => { void initialize() })

  return {
    workbenchRef,
    formRef,
    editorRef,
    gutterRef,
    initialLoading,
    submitting,
    validating,
    publishing,
    form,
    rules,
    dirty,
    busy,
    editingLocked,
    canEdit,
    canPublish,
    languageLabel,
    languageMark,
    fileName,
    workspaceTitle,
    publishMeta,
    updateSummary,
    lineNumbers,
    editorMetrics,
    workflow,
    flowSteps,
    saveStateText,
    saveStateTone,
    scriptPlaceholder,
    helpLines,
    flowStepClass,
    syncEditorScroll,
    handleEditorKeydown,
    enableEditorTabCapture,
    handleWorkbenchKeydown,
    insertSample,
    handleSubmit,
    handleValidate,
    handlePublish,
    requestClose
  }
}
