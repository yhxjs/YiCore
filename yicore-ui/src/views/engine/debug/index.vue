<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div class="art-full-height debug-page">
    <div class="debug-workspace">
      <ElCard shadow="never" class="debug-request-panel">
        <template #header>
          <div class="debug-panel-heading">
            <span class="font-medium">试跑请求</span>
            <ElButton link type="primary" @click="goTraceList">轨迹列表</ElButton>
          </div>
        </template>

        <ElForm
          :label-width="isMobile ? 'auto' : '88px'"
          :label-position="isMobile ? 'top' : 'right'"
          class="debug-form"
        >
        <ElFormItem label="业务流程" required>
          <ElSelect
            v-model="form.chainName"
            filterable
            remote
            :remote-method="loadChains"
            clearable
            placeholder="搜索并选择已发布流程"
            class="w-full"
            :loading="chainLoading"
          >
            <ElOption
              v-for="item in chainOptions"
              :key="item.code"
              :label="formatChainLabel(item)"
              :value="item.code || ''"
            />
          </ElSelect>
        </ElFormItem>

        <ElFormItem v-if="contractState.status !== 'unavailable'" label="输入字段">
          <div v-if="contractState.status === 'loading'" role="status">
            正在加载输入字段，请稍候
          </div>
          <div v-else-if="contractState.status === 'error'" role="alert">
            输入字段加载失败，请重试后再执行
            <ElButton link type="primary" @click="loadInputContract(resolveSelectedChain())">重试</ElButton>
          </div>
          <div v-else-if="contractState.status === 'ready'" class="input-contract">
            <p class="params-help">带 * 的字段必填，默认值已填入。修改字段会同步到下方 JSON。</p>
            <div :inert="!!paramsError" :class="{ 'params-paused': !!paramsError }">
              <SchemaValueInput :schema="contractState.schema" :model-value="inputParams" label="流程输入" root direct :errors="fieldErrors" @update:model-value="setParams" />
            </div>
          </div>
        </ElFormItem>

        <ElFormItem label="请求参数">
          <div class="params-toolbar">
            <span class="params-help">JSON · 可直接粘贴参数</span>
            <ElSpace>
              <ElButton link type="primary" :disabled="!!paramsError" @click="formatParams">格式化</ElButton>
              <ElButton link type="primary" :disabled="!!paramsError" @click="copyParams">复制 JSON</ElButton>
            </ElSpace>
          </div>
          <ElInput
            v-model="paramsText"
            type="textarea"
            :rows="10"
            placeholder='请输入 JSON 对象，例如：{"customer":{"id":"C-1"}}'
            class="params-textarea"
            aria-label="请求参数 JSON"
            @change="formatParams"
          />
          <ElAlert v-if="paramsError" :title="`${paramsError}，修正后会继续同步字段。`" type="error" :closable="false" show-icon role="alert" class="params-error" />
          <div class="text-xs text-g-500 mt-1">
            参数对象对应 input 命名空间，不需要额外包裹 input 层
          </div>
        </ElFormItem>

        <ElFormItem>
          <ElSpace>
            <ElButton
              type="primary"
              :loading="executing"
              :disabled="chainLoading || contractState.status === 'loading' || contractState.status === 'error'"
              @click="handleExecute"
            >
              执行试跑
            </ElButton>
            <ElButton @click="resetForm">重置参数</ElButton>
          </ElSpace>
        </ElFormItem>
        </ElForm>
      </ElCard>

      <ElCard shadow="never" class="debug-result-panel" data-testid="debug-result-panel">
      <template #header>
        <div class="debug-panel-heading">
          <span class="font-medium">执行结果</span>
          <ElSpace>
            <ElButton
              v-if="result?.traceId"
              type="primary"
              link
              @click="goTraceDetail(result.traceId)"
            >
              查看轨迹
            </ElButton>
            <ElButton v-if="result?.traceId" link @click="copyTraceId(result.traceId)">
              复制 traceId
            </ElButton>
          </ElSpace>
        </div>
      </template>

      <div v-if="!result" data-testid="debug-result-empty" class="debug-result-empty">
        执行后显示结果
      </div>

      <template v-else>
      <ElDescriptions :column="isMobile ? 1 : 2" border class="debug-result-descriptions">
        <ElDescriptionsItem label="执行状态">
          <ElTag :type="result.executionStatus === 'UNKNOWN' ? 'warning' : result.success ? 'success' : 'danger'" size="small">
            {{ result.executionStatus === 'UNKNOWN' ? '结果未知' : result.success ? '成功' : '失败' }}
          </ElTag>
        </ElDescriptionsItem>
        <ElDescriptionsItem label="耗时">
          {{ result.durationMs != null ? `${result.durationMs} ms` : '-' }}
        </ElDescriptionsItem>
        <ElDescriptionsItem label="traceId" :span="2">
          <span class="font-mono break-all">{{ result.traceId || '-' }}</span>
        </ElDescriptionsItem>
        <ElDescriptionsItem label="流程标识">
          <span class="font-mono">{{ result.chainCode || '-' }}</span>
        </ElDescriptionsItem>
        <ElDescriptionsItem label="固定版本">
          <span class="font-mono" data-testid="debug-chain-version">
            {{ result.chainVersion || '-' }}
          </span>
        </ElDescriptionsItem>
        <ElDescriptionsItem label="编译哈希" :span="2">
          <span class="font-mono break-all" data-testid="debug-compiled-hash">
            {{ result.compiledHash || '-' }}
          </span>
        </ElDescriptionsItem>
        <ElDescriptionsItem label="轨迹状态">
          <ElTag :type="traceStatusMeta.type" size="small" data-testid="debug-trace-status">
            {{ traceStatusMeta.label }}
          </ElTag>
        </ElDescriptionsItem>
        <ElDescriptionsItem label="最后事件序列">
          {{ result.lastEventSequence ?? '-' }}
        </ElDescriptionsItem>
        <ElDescriptionsItem label="消息" :span="2">
          {{ result.message || '-' }}
        </ElDescriptionsItem>
        <ElDescriptionsItem label="返回数据" :span="2">
          <pre class="result-pre">{{ formatData(result.data) }}</pre>
        </ElDescriptionsItem>
      </ElDescriptions>

      <div class="debug-steps-heading">步骤明细</div>
      <div class="debug-steps-wrap">
      <ElTable :data="result.steps || []" border stripe empty-text="暂无步骤数据" class="debug-steps-table">
        <ElTableColumn prop="stepOrder" label="序号" width="70" align="center" />
        <ElTableColumn prop="nodeId" label="节点ID" min-width="120" show-overflow-tooltip />
        <ElTableColumn prop="nodeName" label="节点名称" min-width="120" show-overflow-tooltip />
        <ElTableColumn prop="nodeType" label="类型" width="110" align="center" />
        <ElTableColumn label="状态" width="90" align="center">
          <template #default="{ row }">
            <ElTag :type="row.success === 1 ? 'success' : 'danger'" size="small">
              {{ row.success === 1 ? '成功' : '失败' }}
            </ElTag>
          </template>
        </ElTableColumn>
        <ElTableColumn prop="durationMs" label="耗时(ms)" width="100" align="center" />
        <ElTableColumn prop="errorMsg" label="错误信息" min-width="160" show-overflow-tooltip />
        <ElTableColumn prop="startTime" label="开始时间" width="170" align="center" />
      </ElTable>
      </div>
      </template>
    </ElCard>
    </div>
  </div>
</template>

<script setup lang="ts">
  import { ElMessage, ElMessageBox } from 'element-plus'
  import { computed, onMounted, onUnmounted, reactive, ref, shallowRef, unref, watch } from 'vue'
  import { useRoute, useRouter } from 'vue-router'
  import { useClipboard, useMediaQuery } from '@vueuse/core'
  import { fetchFlow, fetchFlows, fetchPublishedFlowContract } from '@/api/engine/business-flow'
  import type { FlowSummary } from '@/types/engine/business-flow'
  import {
    fetchDebugExecute,
    isDebugOutcomeUnknown,
    type YcDebugResultVO
  } from '@/api/engine/execute.ts'
  import { fieldType, isObject, typeLabels, validateFields, type FieldSchema, type FieldViolation } from '@/types/engine/field-schema'
  import { beginRequest, cancelRequest, createRequestOwner, ownsRequest } from '@/utils/request-owner'
  import SchemaValueInput from '@/components/schema/SchemaValueInput.vue'

  defineOptions({ name: 'EngineDebug' })

  const route = useRoute()
  const router = useRouter()
  const { copy, isSupported } = useClipboard()
  const isMobile = useMediaQuery('(max-width: 767px)')

  const chainLoading = ref(false)
  const chainOptions = ref<FlowSummary[]>([])
  const executing = ref(false)
  const result = ref<YcDebugResultVO | null>(null)
  type InputContractState =
    | { status: 'unavailable' }
    | { status: 'loading' | 'error'; chainId: string }
    | { status: 'ready'; chainId: string; versionNo: number; schema: FieldSchema }
  const contractState = shallowRef<InputContractState>({ status: 'unavailable' })
  const contractOwner = createRequestOwner()

  const traceStatusMeta = computed(() => {
    if (result.value?.traceStatus === 'COMPLETE') return { label: '完整', type: 'success' as const }
    if (result.value?.traceStatus === 'INCOMPLETE') return { label: '轨迹不完整', type: 'warning' as const }
    if (result.value?.traceStatus === 'UNKNOWN') return { label: '状态未知', type: 'info' as const }
    if (result.value?.traceStatus === 'RUNNING') return { label: '执行中', type: 'primary' as const }
    return { label: '-', type: 'info' as const }
  })

  const form = reactive({
    chainName: ''
  })

  const paramsText = ref('{}')
  const inputParams = ref<Record<string, unknown>>({})
  const paramsError = ref('')
  const fieldErrors = ref<FieldViolation[]>([])

  const formatChainLabel = (item: FlowSummary) => `${item.name}（${item.code}）`

  const resolveSelectedChain = (): FlowSummary | undefined => {
    const name = form.chainName?.trim()
    if (!name) return undefined
    return chainOptions.value.find((c) => c.code === name)
  }

  const validSchemaShape = (value: unknown, depth = 0): value is FieldSchema => {
    if (!isObject(value) || depth > 16) return false
    const types = Array.isArray(value.type) ? value.type : [value.type]
    if (types.length !== 1 && !(types.length === 2 && types.includes('null'))) return false
    const type = types.find(item => item !== 'null')
    if (typeof type !== 'string' || !Object.hasOwn(typeLabels, type)) return false
    if (value.enum !== undefined && !Array.isArray(value.enum)) return false
    if (type === 'object') {
      if (value.properties !== undefined && !isObject(value.properties)) return false
      const properties = isObject(value.properties) ? value.properties : {}
      if (!Object.values(properties).every(child => validSchemaShape(child, depth + 1))) return false
      if (value.required !== undefined && (!Array.isArray(value.required)
        || !value.required.every(key => typeof key === 'string' && Object.hasOwn(properties, key)))) return false
    }
    return type !== 'array' || validSchemaShape(value.items, depth + 1)
  }

  const loadInputContract = async (chain?: FlowSummary) => {
    if (chain?.id == null || chain.id === '') {
      cancelRequest(contractOwner)
      contractState.value = { status: 'unavailable' }
      return
    }
    const chainId = chain.id
    const { sequence, controller } = beginRequest(contractOwner)
    contractState.value = { status: 'loading', chainId }
    try {
      const contract = await fetchPublishedFlowContract(chainId, controller.signal)
      if (!ownsRequest(contractOwner, sequence, controller)) return
      if (!contract || !Number.isSafeInteger(contract.version) || contract.version <= 0
        || !validSchemaShape(contract.inputSchema) || contract.inputSchema.type !== 'object') throw new Error('输入字段无效')
      contractState.value = { status: 'ready', chainId, versionNo: contract.version, schema: contract.inputSchema }
      formatParams()
    } catch {
      if (!ownsRequest(contractOwner, sequence, controller)) return
      contractState.value = { status: 'error', chainId }
    }
  }

  let searchSequence = 0
  const loadChains = async (keyword = '') => {
    const sequence = ++searchSequence
    const flowId = route.query.flowId
    chainLoading.value = true
    try {
      const res = await fetchFlows({ keyword })
      if (!keyword && typeof flowId === 'string' && flowId && !res.list.some(flow => flow.id === flowId)) {
        res.list.unshift(await fetchFlow(flowId))
      }
      if (sequence === searchSequence) {
        const selected = resolveSelectedChain()
        const options = res.list.filter(flow => Number.isInteger(flow.publishedVersion) && (flow.publishedVersion ?? 0) > 0)
        if (selected && !res.list.some(flow => flow.id === selected.id)) options.unshift(selected)
        chainOptions.value = options
      }
    } catch {
      if (sequence === searchSequence) chainOptions.value = []
    } finally {
      if (sequence === searchSequence) chainLoading.value = false
    }
  }

  const applyRouteQuery = () => {
    const chainName = route.query.chainName
    if (typeof chainName === 'string' && chainName.trim()) {
      form.chainName = chainName.trim()
    }
  }

  const parseParams = (): Record<string, unknown> => {
    const raw = paramsText.value?.trim()
    if (!raw) return {}
    let parsed: unknown
    try {
      parsed = JSON.parse(raw)
    } catch {
      throw new Error('请求参数不是合法 JSON')
    }
    if (parsed === null || Array.isArray(parsed) || typeof parsed !== 'object') {
      throw new Error('请求参数须为 JSON 对象')
    }
    return parsed as Record<string, unknown>
  }

  function applyDefaults(schema: FieldSchema, value: unknown): unknown {
    if (value === undefined && Object.hasOwn(schema, 'default')) value = structuredClone(schema.default)
    if (fieldType(schema) === 'object' && isObject(value)) {
      const current = value
      return Object.fromEntries([...new Set([...Object.keys(current), ...Object.keys(schema.properties || {})])].flatMap(name => {
        const child = Object.hasOwn(current, name) ? current[name] : undefined
        const next = Object.hasOwn(schema.properties || {}, name) ? applyDefaults(schema.properties![name]!, child) : child
        return next === undefined ? [] : [[name, next]]
      }))
    }
    if (fieldType(schema) === 'array' && Array.isArray(value)) return value.map(item => applyDefaults(schema.items!, item))
    return value
  }

  function setParams(value: unknown) {
    paramsText.value = JSON.stringify(value, null, 2)
  }

  function formatParams() {
    if (paramsError.value) return
    const params = parseParams()
    setParams(contractState.value.status === 'ready' ? applyDefaults(contractState.value.schema, params) : params)
  }

  async function copyParams() {
    if (paramsError.value) return
    formatParams()
    await copyText(paramsText.value, '请求参数 JSON 已复制')
  }

  watch(paramsText, () => {
    fieldErrors.value = []
    try { inputParams.value = parseParams(); paramsError.value = '' }
    catch (error: unknown) { paramsError.value = error instanceof Error ? error.message : '参数解析失败' }
  }, { flush: 'sync' })

  const handleExecute = async () => {
    const chainName = form.chainName?.trim()
    if (!chainName) {
      ElMessage.warning('请选择业务流程')
      return
    }
    if (chainLoading.value || contractState.value.status === 'loading') {
      ElMessage.warning('正在加载输入字段，请稍候')
      return
    }
    if (contractState.value.status === 'error') {
      ElMessage.warning('输入字段加载失败，请重试后再执行')
      return
    }
    if (contractState.value.status !== 'ready') {
      ElMessage.warning('请选择已发布流程并加载输入字段')
      return
    }
    const contractSequence = contractOwner.sequence
    let params: Record<string, unknown>
    try {
      params = parseParams()
    } catch (error: unknown) {
      ElMessage.warning(error instanceof Error ? error.message : '参数解析失败')
      return
    }

    const checked = validateFields(contractState.value.schema, params)
    fieldErrors.value = checked.errors
    if (checked.errors.length > 0) {
      ElMessage.warning(`输入字段校验失败：${checked.errors.map(error => error.path + ' ' + error.code).join('、')}`)
      return
    }

    if (result.value?.executionStatus === 'UNKNOWN') {
      try {
        await ElMessageBox.confirm('原执行可能仍在运行，请先查看轨迹。重新执行可能重复产生业务结果。',
          '确认重新执行', { type: 'warning', confirmButtonText: '重新执行', cancelButtonText: '返回查询' })
      } catch {
        return
      }
    }

    if (contractSequence !== contractOwner.sequence || chainName !== form.chainName?.trim()) {
      ElMessage.warning('业务流程或输入字段已变化，请重新执行试跑')
      return
    }
    setParams(checked.value)
    const traceId = Array.from(crypto.getRandomValues(new Uint8Array(16)),
      byte => byte.toString(16).padStart(2, '0')).join('')
    executing.value = true
    result.value = null
    try {
      const res = await fetchDebugExecute({
        chainName,
        params: checked.value as Record<string, unknown>,
        traceId
      })
      result.value = res
      if (res?.success) {
        ElMessage.success(res.message || '执行成功')
      } else {
        ElMessage.warning(res?.message || '执行失败')
      }
    } catch (error: unknown) {
      result.value = isDebugOutcomeUnknown(error) ? {
        executionStatus: 'UNKNOWN',
        traceStatus: 'UNKNOWN',
        traceId,
        message: '未收到执行结果，原执行可能仍在运行。请先查看轨迹，再决定是否重新执行。',
        steps: []
      } : {
        success: false,
        message: error instanceof Error ? error.message : '执行失败',
        steps: []
      }
    } finally {
      executing.value = false
    }
  }

  const resetForm = () => {
    setParams({})
    formatParams()
    fieldErrors.value = []
    result.value = null
  }

  const formatData = (data: unknown) => {
    if (data == null) return '-'
    if (typeof data === 'string') return data
    try {
      return JSON.stringify(data, null, 2)
    } catch {
      return String(data)
    }
  }

  const copyTraceId = (traceId: string) => copyText(traceId, 'traceId 已复制')

  async function copyText(text: string, successMessage: string) {
    try {
      if (unref(isSupported)) {
        await copy(text)
      } else if (navigator.clipboard?.writeText) {
        await navigator.clipboard.writeText(text)
      } else {
        ElMessage.warning('当前环境不支持复制')
        return
      }
      ElMessage.success(successMessage)
    } catch {
      ElMessage.error('复制失败')
    }
  }

  const goTraceDetail = (traceId: string) => {
    router.push({
      path: '/engine/trace',
      query: { traceId }
    })
  }

  const goTraceList = () => {
    router.push({ path: '/engine/trace' })
  }

  onMounted(async () => {
    applyRouteQuery()
    await loadChains()
  })

  watch(
    [() => route.query.chainName, () => route.query.flowId],
    () => { applyRouteQuery(); void loadChains() }
  )

  watch(
    [() => form.chainName?.trim(), () => resolveSelectedChain()?.id,
      () => resolveSelectedChain()?.publishedVersion],
    ([chainName], [previousName]) => {
      if (chainName !== previousName) setParams({})
      void loadInputContract(resolveSelectedChain())
    },
    { flush: 'sync' }
  )

  onUnmounted(() => {
    cancelRequest(contractOwner)
  })
</script>

<style scoped src="./debug-workspace.css" />
