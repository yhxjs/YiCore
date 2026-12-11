<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <section class="mapping-editor" aria-label="清洗与映射配置">
    <h2>清洗与映射</h2>
    <p class="help">为输出字段选择来源，再添加 JSON 取值、数值运算或文本清洗。多个操作按顺序执行。</p>
    <div class="new-field"><ElInput v-model="newName" aria-label="映射输出新字段名" placeholder="输出字段名，如 amount" @keydown.enter.prevent="addField" /><ElButton :disabled="!validName" @click="addField">添加字段</ElButton></div>
    <p v-if="newName && !validName" class="help">字段名不能重复或含点号，保留字段名不可使用。</p>
    <section v-for="(field, key) in schema.properties" :key="key" class="mapping-field" :aria-label="`映射字段 ${key}`">
      <div class="field-heading"><strong>{{ field.title || key }}</strong><ElSelect :model-value="fieldType(field)" :aria-label="`${key}类型`" placeholder="选择字段类型" @update:model-value="changeType(String(key), $event)"><ElOption v-for="(name, type) in typeLabels" :key="type" :label="name" :value="type" /></ElSelect><ElButton link type="danger" :aria-label="`删除字段 ${key}`" @click="removeField(String(key))">删除</ElButton></div>
      <FlowBindingEditor :schema="field" :label="field.title || String(key)" :model-value="node.inputs?.[String(key)]" :sources="sources" @update:model-value="setBinding(String(key), $event)" />
      <ElButton v-if="exposeInputs" link type="primary" :aria-label="`将${field.title || key}设为组件输入`" :disabled="isExposed(String(key))" @click="emit('expose', String(key))">{{ isExposed(String(key)) ? '已关联组件输入' : '设为组件输入' }}</ElButton>
      <details><summary>字段结构与高级设置</summary><ElCheckbox :model-value="schema.required?.includes(String(key))" @update:model-value="setRequired(String(key), !!$event)">必填输出</ElCheckbox><SchemaDefinitionEditor :model-value="field" :label="String(key)" compact @update:model-value="updateField(String(key), $event)" /></details>
    </section>
  </section>
</template>
<script setup lang="ts">
import { computed, ref } from 'vue'
import type { BusinessFlowNode, FlowBinding } from '@/types/engine/business-flow'
import { emptyObjectSchema, fieldType, nullableField, typeLabels, type FieldSchema, type FieldType } from '@/types/engine/field-schema'
import SchemaDefinitionEditor from '@/components/schema/SchemaDefinitionEditor.vue'
import FlowBindingEditor from './FlowBindingEditor.vue'
import type { SourceField } from './flow-model'
const props = defineProps<{ node: BusinessFlowNode; sources: SourceField[]; exposeInputs?: boolean }>()
const emit = defineEmits<{ patch: [value: Partial<BusinessFlowNode>]; expose: [key: string] }>()
const schema = computed(() => props.node.outputSchema ?? emptyObjectSchema())
const newName = ref('')
const validName = computed(() => !!newName.value.trim() && !newName.value.includes('.') && !['__proto__', 'constructor', 'prototype'].includes(newName.value.trim()) && !Object.hasOwn(schema.value.properties ?? {}, newName.value.trim()))
const isExposed = (key: string) => props.node.inputs?.[key]?.kind === 'INPUT' && props.node.inputs[key]?.path?.length === 1 && props.node.inputs[key]?.path?.[0] === key
function updateField(key: string, field: FieldSchema) { emit('patch', { outputSchema: { ...schema.value, properties: { ...schema.value.properties, [key]: field } } }) }
function addField() {
  if (!validName.value) return
  const key = newName.value.trim()
  emit('patch', { outputSchema: { ...schema.value, properties: { ...schema.value.properties, [key]: { type: 'string' } } }, inputs: { ...props.node.inputs, [key]: { kind: 'INPUT', path: [''] } } })
  newName.value = ''
}
function removeField(key: string) {
  const properties = { ...schema.value.properties }, inputs = { ...props.node.inputs }; delete properties[key]; delete inputs[key]
  emit('patch', { outputSchema: { ...schema.value, properties, required: schema.value.required?.filter(name => name !== key) }, inputs })
}
function changeType(key: string, type: FieldType) {
  const field = schema.value.properties![key]!
  updateField(key, { type: nullableField(field) ? [type, 'null'] : type, ...(field.title ? { title: field.title } : {}), ...(field['x-sensitive'] ? { 'x-sensitive': true } : {}), ...(type === 'object' ? { properties: {} } : type === 'array' ? { items: { type: 'string' as const } } : {}) })
}
function setBinding(key: string, binding?: FlowBinding) { const inputs = { ...props.node.inputs }; if (binding) inputs[key] = binding; else delete inputs[key]; emit('patch', { inputs }) }
function setRequired(key: string, required: boolean) { const keys = new Set(schema.value.required); if (required) keys.add(key); else keys.delete(key); emit('patch', { outputSchema: { ...schema.value, required: [...keys] } }) }
</script>
<style scoped>
.mapping-editor, .mapping-field { display: flex; flex-direction: column; gap: 12px; min-width: 0; }
h2 { font-size: 14px; margin: 4px 0 0; }
.help { margin: 0; color: var(--yc-color-text-secondary); font-size: 13px; line-height: 1.6; }
.new-field, .field-heading { display: flex; align-items: center; gap: 8px; }
.field-heading strong { flex: 1; overflow-wrap: anywhere; min-width: 0; }
.field-heading .el-select { width: 100px; flex: 0 0 100px; }
.mapping-field { border-top: 1px solid var(--yc-color-border); padding-top: 14px; }
.mapping-field > .el-button { align-self: flex-start; }
summary { cursor: pointer; color: var(--yc-color-text-secondary); font-size: 13px; }
details[open] summary { margin-bottom: 10px; }
</style>
