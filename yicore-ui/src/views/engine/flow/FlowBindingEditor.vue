<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div class="binding-editor">
    <ElSelect :model-value="mode" :aria-label="`${label}来源方式`" placeholder="选择字段来源" @update:model-value="changeMode">
      <ElOption label="不提供（使用字段默认值）" value="MISSING" /><ElOption label="固定值" value="CONSTANT" /><ElOption label="引用字段" value="REFERENCE" />
      <ElOption v-if="allowProcessing && fieldType(schema) === 'object'" label="逐个构造字段" value="OBJECT" />
    </ElSelect>
    <SchemaValueInput v-if="mode === 'CONSTANT'" :schema="sourceSchema" :label="`${label}固定值`" :model-value="modelValue?.value" @update:model-value="updateBinding($event === undefined ? undefined : { kind: 'CONSTANT', value: $event })" />
    <div v-if="mode === 'OBJECT'" class="object-bindings"><ElFormItem v-for="(field, key) in schema.properties" :key="key" :label="`${field.title || key}${schema.required?.includes(String(key)) ? ' *' : ''}`"><FlowBindingEditor :schema="field" :label="`${label}/${field.title || key}`" :model-value="modelValue?.fields?.[String(key)]" :sources="sources" :allow-processing="allowProcessing" @update:model-value="setField(String(key), $event)" /></ElFormItem></div>
    <template v-if="mode === 'REFERENCE'">
      <ElSelect :model-value="sourceKey" :aria-label="`${label}来源字段`" placeholder="选择已执行节点的字段" filterable @update:model-value="selectSource">
        <ElOption v-for="source in sources" :key="source.key" :label="`${source.label}（${typeLabels[fieldType(source.schema)]}）${!compatible(source.schema) ? ' · 需要转换' : ''}`" :value="source.key" :disabled="!allowProcessing && !compatible(source.schema)" />
      </ElSelect>
      <p v-if="modelValue && !sourceKey && (modelValue.nodeId || modelValue.path?.some(Boolean))" class="binding-error" role="alert">原字段已移除或在当前路径不可用，请重新选择。</p>
      <ElCheckbox v-if="allowFallback" :model-value="modelValue?.hasDefault" @update:model-value="setDefault(!!$event)">来源缺失时使用默认值</ElCheckbox>
      <SchemaValueInput v-if="allowFallback && modelValue?.hasDefault" :schema="sourceSchema" :label="`${label}缺失默认值`" :model-value="modelValue.defaultValue" @update:model-value="emit('update:modelValue', { ...modelValue!, defaultValue: $event })" />
    </template>
    <FlowTransformEditor v-if="allowProcessing && mode !== 'OBJECT'" :model-value="modelValue?.steps ?? []" :schema="sourceSchema" :target-schema="schema" :sources="sources" :label="label" :disabled="!modelValue || (mode === 'REFERENCE' && !sourceKey)" @update:model-value="modelValue && emit('update:modelValue', { ...modelValue, steps: $event })" />
  </div>
</template>
<script setup lang="ts">
import { computed } from 'vue'
import SchemaValueInput from '@/components/schema/SchemaValueInput.vue'
import FlowTransformEditor from './FlowTransformEditor.vue'
import { fieldType, nullableField, seedValue, typeLabels, type FieldSchema } from '@/types/engine/field-schema'
import type { FlowBinding } from '@/types/engine/business-flow'
import type { SourceField } from './flow-model'
const props = withDefaults(defineProps<{ modelValue?: FlowBinding; schema: FieldSchema; label: string; sources: SourceField[]; allowFallback?: boolean; allowProcessing?: boolean }>(), { allowFallback: true, allowProcessing: true })
const emit = defineEmits<{ 'update:modelValue': [value: FlowBinding | undefined] }>()
const mode = computed(() => !props.modelValue ? 'MISSING' : props.modelValue.kind === 'CONSTANT' ? 'CONSTANT' : props.modelValue.kind === 'OBJECT' ? 'OBJECT' : 'REFERENCE')
const sourceKey = computed(() => props.sources.find(source => source.binding.kind === props.modelValue?.kind && source.binding.nodeId === props.modelValue?.nodeId && JSON.stringify(source.binding.path) === JSON.stringify(props.modelValue?.path ?? []))?.key)
const sourceSchema = computed<FieldSchema>(() => {
  if (props.modelValue?.kind === 'CONSTANT' && props.modelValue.steps?.length) {
    const type = typeof props.modelValue.value
    if (type === 'string' || type === 'number' || type === 'boolean') return { type }
  }
  return props.sources.find(s => s.key === sourceKey.value)?.schema ?? props.schema
})
function compatible(source: FieldSchema) { return (!nullableField(source) || nullableField(props.schema)) && (fieldType(source) === fieldType(props.schema) || fieldType(source) === 'integer' && fieldType(props.schema) === 'number') }
function changeMode(mode: string) { emit('update:modelValue', mode === 'MISSING' ? undefined : mode === 'CONSTANT' ? { kind: 'CONSTANT', value: seedValue(props.schema) } : mode === 'OBJECT' ? { kind: 'OBJECT', fields: {} } : { kind: 'INPUT', path: [''] }) }
function updateBinding(value?: FlowBinding) { emit('update:modelValue', value && props.modelValue?.steps?.length ? { ...value, steps: props.modelValue.steps } : value) }
function selectSource(key: string) { const source = props.sources.find(s => s.key === key); if (source) updateBinding({ ...source.binding }) }
function setField(key: string, value?: FlowBinding) { const fields = { ...props.modelValue?.fields }; if (value) fields[key] = value; else delete fields[key]; emit('update:modelValue', { kind: 'OBJECT', fields }) }
function setDefault(enabled: boolean) { if (props.modelValue) emit('update:modelValue', { ...props.modelValue, hasDefault: enabled, defaultValue: enabled ? seedValue(sourceSchema.value) : undefined }) }
</script>
<style scoped>
.binding-editor { display: flex; flex-direction: column; gap: 10px; width: 100%; min-width: 0; }
.binding-error { color: var(--el-color-danger); font-size: 13px; margin: 0; }
.object-bindings { padding: 10px; border-left: 2px solid var(--yc-color-border); }
</style>
