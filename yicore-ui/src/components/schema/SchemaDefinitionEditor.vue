<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div class="definition-editor">
    <template v-if="!root">
      <div class="definition-row">
        <ElSelect :model-value="type" :aria-label="`${label}类型`" placeholder="选择字段类型" @update:model-value="changeType"><ElOption v-for="(name, key) in typeLabels" :key="key" :label="name" :value="key" /></ElSelect>
        <ElInput :model-value="modelValue.title" :aria-label="`${label}显示名`" placeholder="中文显示名" @update:model-value="patch({ title: $event })" />
      </div>
      <details :open="!compact" class="field-options">
      <summary v-show="compact">更多字段设置</summary>
      <div class="definition-row">
        <ElCheckbox :model-value="nullableField(modelValue)" @update:model-value="patch({ type: $event ? [type, 'null'] : type })">允许空值</ElCheckbox>
        <ElCheckbox :model-value="modelValue['x-sensitive']" @update:model-value="patch({ 'x-sensitive': !!$event })">敏感字段</ElCheckbox>
      </div>
      <ElInput :model-value="modelValue.description" :aria-label="`${label}说明`" placeholder="填写说明" @update:model-value="patch({ description: $event })" />
      <ElSelect v-if="type === 'string'" :model-value="modelValue.format || ''" :aria-label="`${label}格式`" placeholder="选择格式" @update:model-value="setFormat">
        <ElOption label="普通文本" value="" /><ElOption label="日期（年-月-日）" value="date" /><ElOption label="日期时间（含时区）" value="date-time" /><ElOption label="精确小数文本" value="decimal" />
      </ElSelect>
      <div class="definition-row" v-if="type === 'number' || type === 'integer'">
        <ElInputNumber :model-value="modelValue.minimum" :aria-label="`${label}最小值`" placeholder="最小值" @update:model-value="patch({ minimum: $event })" />
        <ElInputNumber :model-value="modelValue.maximum" :aria-label="`${label}最大值`" placeholder="最大值" @update:model-value="patch({ maximum: $event })" />
      </div>
      <details>
        <summary>默认值与允许值</summary>
        <ElCheckbox :model-value="Object.hasOwn(modelValue, 'default')" @update:model-value="toggleDefault">设置默认值</ElCheckbox>
        <SchemaValueInput v-if="Object.hasOwn(modelValue, 'default')" :schema="withoutDefault" :model-value="modelValue.default" :label="`${label}默认值`" @update:model-value="setDefault" />
        <ElFormItem label="允许值（可选，JSON 数组）" :error="enumError">
          <ElInput :model-value="enumText" :aria-label="`${label}允许值`" placeholder='例如 ["普通", "会员"]' @change="setEnum" />
        </ElFormItem>
      </details>
      </details>
    </template>
    <template v-if="type === 'object'">
      <fieldset v-for="(field, name) in modelValue.properties" :key="name">
        <legend>{{ name }}</legend>
        <div class="field-actions">
          <ElCheckbox :model-value="modelValue.required?.includes(String(name))" @update:model-value="setRequired(String(name), !!$event)">必填</ElCheckbox>
          <ElButton link type="danger" :aria-label="`删除字段 ${name}`" @click="removeField(String(name))">删除字段</ElButton>
        </div>
        <SchemaDefinitionEditor :model-value="field" :label="String(name)" :depth="depth + 1" :compact="compact" @update:model-value="updateField(String(name), $event)" @validity="childValidity[String(name)] = $event" />
      </fieldset>
      <div class="definition-row">
        <ElInput v-model="newName" :aria-label="`${label}新字段名`" placeholder="字段名，如 customerId" @keydown.enter.prevent="addField" />
        <ElButton :disabled="depth >= 15 || !validNewName" @click="addField">添加字段</ElButton>
      </div>
      <p v-if="newName && !validNewName" class="help">字段名不能重复或含点号；保留字段名不可使用。</p>
    </template>
    <template v-if="type === 'array'">
      <ElInputNumber :model-value="modelValue.maxItems" :min="0" :max="1000" :aria-label="`${label}最大记录数`" placeholder="最大记录数" @update:model-value="patch({ maxItems: $event })" />
      <fieldset><legend>列表元素</legend><SchemaDefinitionEditor :model-value="modelValue.items!" :label="`${label}元素`" :depth="depth + 1" :compact="compact" @update:model-value="patch({ items: $event })" @validity="childValidity.items = $event" /></fieldset>
    </template>
  </div>
</template>
<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { fieldType, nullableField, typeLabels, seedValue, type FieldSchema, type FieldType } from '@/types/engine/field-schema'
import SchemaValueInput from './SchemaValueInput.vue'
const props = withDefaults(defineProps<{ modelValue: FieldSchema; label: string; root?: boolean; depth?: number; compact?: boolean }>(), { depth: 0 })
const emit = defineEmits<{ 'update:modelValue': [schema: FieldSchema]; validity: [valid: boolean] }>()
const type = computed(() => fieldType(props.modelValue))
const newName = ref('')
const enumError = ref('')
const childValidity = ref<Record<string, boolean>>({})
watch(() => !enumError.value && Object.values(childValidity.value).every(Boolean), valid => emit('validity', valid), { immediate: true })
const enumText = computed(() => props.modelValue.enum ? JSON.stringify(props.modelValue.enum) : '')
const withoutDefault = computed(() => { const schema = { ...props.modelValue }; delete schema.default; return schema })
const validNewName = computed(() => !!newName.value.trim() && !newName.value.includes('.') && !['__proto__', 'prototype', 'constructor'].includes(newName.value.trim()) && !Object.hasOwn(props.modelValue.properties || {}, newName.value.trim()))
function patch(values: Partial<FieldSchema>) { emit('update:modelValue', { ...props.modelValue, ...values }) }
function changeType(value: FieldType) {
  enumError.value = ''; childValidity.value = {}
  const next: FieldSchema = { type: value, title: props.modelValue.title, description: props.modelValue.description, 'x-sensitive': props.modelValue['x-sensitive'] }
  if (value === 'object') { next.properties = {}; next.additionalProperties = false }
  if (value === 'array') next.items = { type: 'string' }
  emit('update:modelValue', next)
}
function setFormat(value: string) { const next = { ...props.modelValue }; if (!value) delete next.format; else next.format = value as FieldSchema['format']; emit('update:modelValue', next) }
function updateField(name: string, schema: FieldSchema) { patch({ properties: { ...props.modelValue.properties, [name]: schema } }) }
function addField() { if (!validNewName.value || props.depth >= 15) return; updateField(newName.value.trim(), { type: 'string' }); newName.value = '' }
function removeField(name: string) { const fields = { ...props.modelValue.properties }; delete fields[name]; delete childValidity.value[name]; patch({ properties: fields, required: (props.modelValue.required || []).filter(key => key !== name) }) }
function setRequired(name: string, required: boolean) { const fields = new Set(props.modelValue.required); if (required) fields.add(name); else fields.delete(name); patch({ required: [...fields] }) }
function setDefault(value: unknown) { const next = { ...props.modelValue }; if (value === undefined) delete next.default; else next.default = value; emit('update:modelValue', next) }
function toggleDefault(enabled: unknown) { setDefault(enabled ? seedValue(withoutDefault.value) : undefined) }
function setEnum(text: string) {
  enumError.value = ''
  const next = { ...props.modelValue }
  if (!text.trim()) { delete next.enum; emit('update:modelValue', next); return }
  try { const values: unknown = JSON.parse(text); if (!Array.isArray(values) || !values.length) throw new Error(); next.enum = values; emit('update:modelValue', next) }
  catch { enumError.value = '请输入非空 JSON 数组' }
}
</script>
<style scoped>
.definition-editor { display: flex; flex-direction: column; gap: 12px; min-width: 0; }
.definition-row { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; }
.definition-row > .el-input, .definition-row > .el-select { flex: 1; min-width: 130px; }
fieldset { min-width: 0; margin: 0; padding: 14px; border: 1px solid var(--yc-color-border); border-radius: var(--yc-radius-control); }
legend { padding: 0 6px; overflow-wrap: anywhere; }
.field-actions { display: flex; justify-content: space-between; margin-bottom: 12px; }
summary { cursor: pointer; color: var(--yc-color-text-secondary); margin-bottom: 8px; }
.help { margin: 0; color: var(--yc-color-text-secondary); font-size: 13px; }
.field-options[open] { display: flex; flex-direction: column; gap: 10px; }
</style>
