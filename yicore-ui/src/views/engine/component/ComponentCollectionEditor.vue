<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div class="collection-editor">
    <ElFormItem label="列表来源"><ElSelect :model-value="sourceKey" aria-label="列表来源" placeholder="选择对象列表字段" filterable @update:model-value="setSource"><ElOption v-for="source in listSources" :key="source.key" :label="source.label" :value="source.key" /></ElSelect></ElFormItem>
    <ElFormItem label="最多处理记录数"><ElInputNumber :model-value="settings.maxItems" :min="1" :max="1000" :precision="0" aria-label="最多处理记录数" @update:model-value="patch({ maxItems: $event ?? 100 })" /><p class="help">超过上限时停止执行，不截断列表。</p></ElFormItem>
    <ElFormItem label="错误记录处理"><ElSelect :model-value="settings.failurePolicy" aria-label="错误记录处理" placeholder="选择错误处理策略" @update:model-value="patch({ failurePolicy: $event })"><ElOption label="任一错误使整批失败" value="FAIL" /><ElOption label="跳过错误记录" value="SKIP" /><ElOption label="收集错误下标并继续" value="COLLECT" /></ElSelect></ElFormItem>
      <ElCheckbox :model-value="!!node.condition" @update:model-value="emit('patch', { condition: $event ? { logic: 'RULE', operator: 'EQ' } : undefined })">只处理满足条件的记录</ElCheckbox>
      <FlowConditionEditor v-if="node.condition" :model-value="node.condition" :sources="sources" @update:model-value="emit('patch', { condition: $event })" />
      <ElFormItem label="按输出字段去重"><ElSelect :model-value="settings.distinctPaths?.map(p => JSON.stringify(p)) ?? []" multiple :multiple-limit="10" aria-label="去重字段" placeholder="不去重，或选择最多 10 个字段" @update:model-value="setDistinct"><ElOption v-for="field in distinctFields" :key="field.key" :label="field.label" :value="field.key" /></ElSelect></ElFormItem>
      <p class="help">先筛选来源，再清洗映射，最后按输出字段去重并保留第一条。错误集合只包含下标和错误代码。</p>
  </div>
</template>
<script setup lang="ts">
import { computed } from 'vue'
import type { BusinessFlowNode } from '@/types/engine/business-flow'
import type { SourceField } from '../flow/flow-model'
import { fieldType, type FieldSchema } from '@/types/engine/field-schema'
import FlowConditionEditor from '../flow/FlowConditionEditor.vue'
const props = defineProps<{ node: BusinessFlowNode; sources: SourceField[]; listSources: SourceField[] }>()
const emit = defineEmits<{ patch: [value: Partial<BusinessFlowNode>] }>()
const settings = computed(() => props.node.collection ?? { maxItems: 100, failurePolicy: 'FAIL' as const, distinctPaths: [] })
const sourceKey = computed(() => props.listSources.find(s => s.binding.kind === settings.value.source?.kind && s.binding.nodeId === settings.value.source?.nodeId && JSON.stringify(s.binding.path) === JSON.stringify(settings.value.source?.path ?? []))?.key)
function patch(value: Partial<NonNullable<BusinessFlowNode['collection']>>) { emit('patch', { collection: { ...settings.value, ...value } }) }
function setSource(key: string) { const source = props.listSources.find(s => s.key === key); if (source) patch({ source: { ...source.binding } }) }
const distinctFields = computed(() => {
  const result: { key: string; label: string }[] = []
  function fields(schema: FieldSchema, path: string[], label: string, depth = 0) {
    if (depth > 16) return
    if (fieldType(schema) === 'object') Object.entries(schema.properties ?? {}).forEach(([key, field]) => fields(field, [...path, key], label ? `${label} / ${field.title || key}` : field.title || key, depth + 1))
    else if (fieldType(schema) !== 'array') result.push({ key: JSON.stringify(path), label })
  }
  if (props.node.outputSchema) fields(props.node.outputSchema, [], '')
  return result
})
function setDistinct(keys: string[]) { patch({ distinctPaths: keys.map(key => JSON.parse(key) as string[]) }) }
</script>
<style scoped>
.collection-editor { display: flex; flex-direction: column; gap: 10px; }
.help { margin: 6px 0; color: var(--yc-color-text-secondary); font-size: 13px; line-height: 1.6; }
</style>
