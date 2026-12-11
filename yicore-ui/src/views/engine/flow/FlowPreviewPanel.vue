<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div class="preview-panel">
    <p class="help">使用当前已保存草稿试跑。填写{{ component ? '组件' : '流程' }}输入，并为外部数据操作、原子能力、脚本和业务组件提供模拟输出；决策表、字段清洗、条件判断、跳转和循环将实际执行。</p>
    <ElAlert v-if="error" :title="error" type="error" :closable="false" role="alert" />
    <ElForm label-position="top" :disabled="busy">
      <h2>样例输入</h2><SchemaValueInput :schema="draft.document.inputSchema" :model-value="input" label="样例输入" root :errors="inputErrors" @update:model-value="setInput" />
      <section v-for="mock in mockNodes" :key="mock.id" class="mock-section"><h2>{{ mock.name }} · 模拟输出</h2>
        <SchemaValueInput v-if="mock.schema" :schema="mock.schema" :model-value="mocks[mock.id] ?? {}" :label="`${mock.name}模拟输出`" root :errors="mockErrors[mock.id] ?? []" @update:model-value="setMock(mock.id, $event)" />
        <ElAlert v-else :title="`字段契约不可用，请重新打开${component ? '组件规则' : '流程'}并确认使用授权。`" type="warning" :closable="false" />
      </section>
      <ElButton type="primary" :loading="busy" :disabled="busy || mockNodes.some(n => !n.schema)" @click="run">运行样例</ElButton>
    </ElForm>
    <section v-if="result" class="preview-result" aria-label="试跑结果" aria-live="polite">
      <h2>{{ result.success ? '试跑成功' : '试跑未完成' }} · {{ result.durationMs }} ms</h2>
      <p v-if="resultChanged" class="help">样例已修改，下面显示上一次运行结果。</p>
      <ul v-if="result.diagnostics.length"><li v-for="(issue, index) in result.diagnostics" :key="index"><ElButton v-if="issue.nodeId" link type="primary" @click="emit('locate', issue.nodeId)">{{ nodeName(issue.nodeId) }}<span v-if="issue.field"> · {{ issue.field }}</span>：{{ issue.message }}</ElButton><span v-else>{{ issue.field ? `${issue.field}：` : '' }}{{ issue.message }}</span></li></ul>
      <pre v-if="result.success" tabindex="0" :aria-label="component ? '组件输出结果' : '流程输出结果'">{{ JSON.stringify(result.output, null, 2) }}</pre>
      <ElTable v-if="states.length" :data="states" size="small"><ElTableColumn prop="name" label="步骤" /><ElTableColumn label="状态"><template #default="{ row }">{{ row.state === 'SUCCEEDED' ? '已完成' : '发生错误' }}</template></ElTableColumn></ElTable>
      <p class="help">执行标识：{{ result.executionId }}</p>
      <template v-if="result.success && editable">
        <h2>保存为回归样例</h2>
        <ElForm label-position="top" :disabled="busy"><ElFormItem label="样例名称"><ElInput v-model="caseName" aria-label="回归样例名称" maxlength="128" placeholder="例如客户姓名标准化" /></ElFormItem>
          <SchemaValueInput :schema="draft.document.outputSchema" :model-value="expected" label="预期输出" root @update:model-value="expected = isObject($event) ? $event : {}" />
          <p class="help">核对预期输出。敏感字段显示为遮蔽值，需要填写人工构造的预期值；保存时会再次执行并比较结果。</p>
          <ElButton :disabled="busy || resultChanged || !caseName.trim()" @click="saveCase">保存回归样例</ElButton>
        </ElForm>
      </template>
    </section>
  </div>
</template>
<script setup lang="ts">
import { allNodes } from './flow-model'
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { useUserStore } from '@/store/modules/user'
import type { FlowDraft, FlowPreview } from '@/types/engine/business-flow'
import type { BusinessComponent } from '@/api/engine/business-component'
import type { OperationContract } from '@/api/engine/data-access'
import { isObject, validateFields, type FieldViolation } from '@/types/engine/field-schema'
import { previewComponentRules, saveComponentTestCase } from '@/api/engine/business-component'
import { previewFlow, saveFlowTestCase } from '@/api/engine/business-flow'
import SchemaValueInput from '@/components/schema/SchemaValueInput.vue'
const props = defineProps<{ draft: FlowDraft; component?: boolean; components: BusinessComponent[]; operations: OperationContract[] }>()
const emit = defineEmits<{ locate: [id: string] }>()
const user = useUserStore(), caseName = ref(''), expected = ref<Record<string, unknown>>({})
const editable = computed(() => { const permission = props.component ? 'component:edit' : 'flow:edit'; return user.hasPermission(permission) && (user.session?.superAdmin || props.draft.permissions.includes(permission)) })
const input = ref<Record<string, unknown>>({}), mocks = ref<Record<string, Record<string, unknown>>>({}), busy = ref(false), error = ref('')
const result = ref<FlowPreview>(), inputErrors = ref<FieldViolation[]>([]), mockErrors = ref<Record<string, FieldViolation[]>>({}), previous = ref('')
const snapshot = () => JSON.stringify({ input: input.value, mocks: mocks.value })
const resultChanged = computed(() => previous.value !== snapshot())
const mockNodes = computed(() => allNodes(props.draft.document).filter(n => ['DATA', 'COMPONENT', 'ATOMIC', 'SCRIPT'].includes(n.kind)
  && !(props.component && n.kind === 'ATOMIC' && n.capability === 'decisionTable')).map(node => ({ id: node.id, name: node.name,
  schema: ['ATOMIC', 'SCRIPT'].includes(node.kind) ? node.outputSchema : node.kind === 'DATA' ? props.operations.find(o => o.code === node.operationCode && o.version === node.operationVersion)?.outputSchema : props.components.find(c => c.code === node.componentCode && c.version === node.componentVersion)?.outputSchema })))
const states = computed(() => Object.entries(result.value?.nodeStates ?? {}).map(([id, state]) => ({ name: nodeName(id), state })))
function nodeName(id: string) { return allNodes(props.draft.document).find(n => n.id === id)?.name ?? '未知步骤' }
function setInput(value: unknown) { input.value = isObject(value) ? value : {} }
function setMock(id: string, value: unknown) { mocks.value = { ...mocks.value, [id]: isObject(value) ? value : {} } }
async function run() {
  if (busy.value) return
  error.value = ''; inputErrors.value = validateFields(props.draft.document.inputSchema, input.value).errors; mockErrors.value = {}
  for (const node of mockNodes.value) {
    if (!node.schema) { error.value = '请先补齐节点的字段契约。'; return }
    mockErrors.value[node.id] = validateFields(node.schema, mocks.value[node.id] ?? {}).errors
  }
  if (inputErrors.value.length || Object.values(mockErrors.value).some(e => e.length)) { error.value = '请检查标出的样例字段。'; return }
  busy.value = true
  try {
    const samples = Object.fromEntries(mockNodes.value.map(n => [n.id, mocks.value[n.id] ?? {}]))
    result.value = await (props.component ? previewComponentRules : previewFlow)(props.draft.id, props.draft.revision, props.draft.documentHash, input.value, samples); previous.value = snapshot()
    expected.value = isObject(result.value.output) ? JSON.parse(JSON.stringify(result.value.output)) as Record<string, unknown> : {}
  } catch (failure: unknown) { error.value = failure instanceof Error ? failure.message : '试跑失败，请检查配置后重试。' }
  finally { busy.value = false }
}
async function saveCase() {
  if (busy.value || resultChanged.value || !caseName.value.trim() || !editable.value) return
  busy.value = true; error.value = ''
  try {
    await (props.component ? saveComponentTestCase : saveFlowTestCase)(props.draft.id, caseName.value, { revision: props.draft.revision, documentHash: props.draft.documentHash, input: input.value, mocks: Object.fromEntries(mockNodes.value.map(n => [n.id, mocks.value[n.id] ?? {}])) }, expected.value)
    ElMessage.success('回归样例已保存，发布时将自动检查'); caseName.value = ''
  } catch (e) { error.value = e instanceof Error ? e.message : '样例保存失败，请检查预期输出。' }
  finally { busy.value = false }
}
</script>
<style scoped>
.preview-panel { display: flex; flex-direction: column; gap: 16px; }
h2 { margin: 12px 0; font-size: 15px; }
.help { color: var(--yc-color-text-secondary); font-size: 13px; line-height: 1.6; overflow-wrap: anywhere; }
.mock-section { padding-block: 16px; border-top: 1px solid var(--yc-color-border); margin-top: 16px; }
.el-form > .el-button { margin-top: 20px; }
pre { white-space: pre-wrap; overflow-wrap: anywhere; max-height: 360px; overflow: auto; padding: 12px; background: var(--yc-color-surface); border: 1px solid var(--yc-color-border); font-size: 13px; }
ul { padding-left: 20px; }
li :deep(.el-button) { white-space: normal; height: auto; text-align: left; }
</style>
