<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div class="atomic-config">
    <template v-if="node.capability === 'actionTrigger'">
      <ElFormItem label="触发动作"><ElSelect :model-value="actionCode" aria-label="触发动作" placeholder="选择此网关的动作" :loading="actionsLoading" :disabled="actionsLoading || !!actionsError" @update:model-value="selectAction"><ElOption v-for="action in actions" :key="action.code" :label="action.name || action.code" :value="action.code!" /></ElSelect></ElFormItem>
      <ElFormItem label="实例路由"><ElSelect :model-value="routeStrategy" aria-label="实例路由" placeholder="选择实例路由" @update:model-value="emit('patch', { config: { ...node.config, routeStrategy: $event } })"><ElOption label="轮询" value="ROUND_ROBIN" /><ElOption label="随机" value="RANDOM" /><ElOption label="第一个实例" value="FIRST" /><ElOption label="最后一个实例" value="LAST" /></ElSelect></ElFormItem>
      <p class="help">从该网关的在线实例中选择一个执行。调用失败后不会自动重复执行。</p>
      <p v-if="actionsError" class="error" role="alert">{{ actionsError }} <ElButton link @click="loadActions">重新加载</ElButton></p>
      <p v-else-if="!actionsLoading && !actions.length" class="help" role="status">此网关暂无可用动作。</p>
      <p v-else-if="!actionsLoading && actionCode && !selectedAction" class="error" role="alert">当前动作已不可用，请重新选择。</p>
      <p v-else-if="selectedAction?.desc" class="help">{{ selectedAction.desc }}</p>
    </template>
    <p v-else class="help">{{ node.kind === 'SCRIPT' ? `${node.script?.code} · v${node.script?.version}` : node.capability }}</p>
    <slot />
    <details :key="node.id" class="advanced-config">
      <summary>字段结构与高级配置</summary>
      <p class="help">需要调整字段类型、返回结构或固定配置时再展开编辑。</p>
      <h2>{{ node.capability === 'actionTrigger' ? '动作参数结构' : '输入字段结构' }}</h2>
      <SchemaDefinitionEditor :model-value="node.inputSchema ?? emptyObjectSchema()" label="能力输入" root compact @update:model-value="emit('patch', { inputSchema: $event })" />
      <h2>输出结果</h2><p class="help">在 result 字段定义返回值的类型与字段，后续节点可以直接引用。</p>
      <SchemaDefinitionEditor :model-value="node.outputSchema ?? emptyObjectSchema()" label="能力输出" root compact @update:model-value="emit('patch', { outputSchema: $event })" />
      <template v-if="node.kind === 'ATOMIC'"><h2>固定配置 JSON</h2><ElInput v-model="configText" type="textarea" :rows="7" aria-label="能力配置 JSON" spellcheck="false" /><p v-if="error" class="error" role="alert">{{ error }}</p><ElButton @click="apply">应用配置</ElButton></template>
    </details>
  </div>
</template>
<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { fetchActionSubjects, type YcActionMethodVO, type YcActionSubjectVO } from '@/api/engine/action'
import type { BusinessFlowNode } from '@/types/engine/business-flow'
import { emptyObjectSchema, isObject, type FieldSchema } from '@/types/engine/field-schema'
import SchemaDefinitionEditor from '@/components/schema/SchemaDefinitionEditor.vue'
const props = defineProps<{ node: BusinessFlowNode }>()
const emit = defineEmits<{ patch: [value: Partial<BusinessFlowNode>]; subjectsLoaded: [subjects: YcActionSubjectVO[]] }>()
const actions = ref<YcActionMethodVO[]>([]), actionsLoading = ref(false), actionsError = ref('')
const actionCode = computed(() => typeof props.node.config?.actionCode === 'string' ? props.node.config.actionCode : undefined)
const selectedAction = computed(() => actions.value.find(action => action.code === actionCode.value))
const routeStrategy = computed(() => typeof props.node.config?.routeStrategy === 'string' ? props.node.config.routeStrategy : 'ROUND_ROBIN')
let actionsRequest = 0
async function loadActions() {
  const request = ++actionsRequest, subjectCode = props.node.capability === 'actionTrigger' ? props.node.config?.subjectCode : undefined
  actions.value = []; actionsError.value = ''; actionsLoading.value = false
  if (!subjectCode) return
  actionsLoading.value = true
  try {
    const subjects = await fetchActionSubjects()
    if (request !== actionsRequest) return
    emit('subjectsLoaded', subjects)
    const subject = subjects.find(item => item.code === subjectCode)
    if (!subject) { actionsError.value = '此网关已不可用，请重新选择业务网关。'; return }
    actions.value = (subject.actions ?? []).filter(action => action.code)
  } catch { if (request === actionsRequest) actionsError.value = '网关动作加载失败，请重试。' }
  finally { if (request === actionsRequest) actionsLoading.value = false }
}
function selectAction(code: string) {
  const action = actions.value.find(item => item.code === code)
  if (!action || actionsLoading.value || actionsError.value || code === props.node.config?.actionCode) return
  const properties: Record<string, FieldSchema> = {}
  for (const param of action.params ?? []) if (param.name) {
    const type = param.type
    const schema: FieldSchema = type === 'json' ? emptyObjectSchema() : { type: type === 'number' || type === 'boolean' ? type : 'string' }
    properties[param.name] = { ...schema, title: param.label, description: param.desc, ...param.enumOptions?.length ? { enum: param.enumOptions } : {} }
  }
  emit('patch', {
    config: { subjectCode: props.node.config?.subjectCode, actionCode: code, failOnError: props.node.config?.failOnError ?? true, routeStrategy: routeStrategy.value }, inputs: {},
    inputSchema: { type: 'object', properties, required: (action.params ?? []).filter(param => param.name && param.required && !param.defaultValue).map(param => param.name!) },
    outputSchema: { type: 'object', properties: { result: emptyObjectSchema() }, required: ['result'] }
  })
}
watch(() => props.node.capability === 'actionTrigger' ? props.node.config?.subjectCode : undefined, loadActions, { immediate: true })
onBeforeUnmount(() => { ++actionsRequest })
const configText = ref(''), error = ref('')
watch(() => [props.node.id, props.node.config], () => { configText.value = JSON.stringify(props.node.config ?? {}, null, 2); error.value = '' }, { immediate: true, deep: true })
function apply() { try { const value: unknown = JSON.parse(configText.value); if (!isObject(value)) throw new Error('配置必须是 JSON 对象'); emit('patch', { config: value }); error.value = '' } catch (e) { error.value = e instanceof Error ? e.message : 'JSON 无效' } }
</script>
<style scoped>
h2 { font-size: 14px; margin: 18px 0 10px; } .help { color: var(--yc-color-text-secondary); font-size: 13px; line-height: 1.6; } .error { color: var(--el-color-danger); } .el-button { margin-top: 10px; }
.advanced-config { border-top: 1px solid var(--yc-color-border); margin: 16px 0; padding-top: 12px; }
summary { cursor: pointer; font-size: 13px; font-weight: 600; }
summary:focus-visible { outline: 2px solid var(--yc-color-primary); outline-offset: 4px; }
</style>
