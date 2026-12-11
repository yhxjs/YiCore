<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div :role="composite ? 'group' : undefined" :aria-label="composite ? label : undefined" :aria-describedby="composite ? fieldAria['aria-describedby'] : undefined" :aria-invalid="composite ? fieldAria['aria-invalid'] : undefined" class="schema-value" :class="{ 'schema-value-direct': direct, 'schema-value-root': root, 'schema-value-composite': composite }">
    <div v-if="!root" class="field-heading">
      <label :for="controlId">{{ label }}<span v-if="required" aria-label="必填"> *</span><span v-if="direct" class="field-type">{{ typeLabels[type] }}</span></label>
      <ElSelect v-field-aria="fieldAria" v-if="!direct || !required || nullableField(schema) || type === 'object' || type === 'array'" :model-value="mode" :aria-label="`${label}的填写方式`" placeholder="选择填写方式" size="small" class="mode" @update:model-value="changeMode">
        <ElOption :label="Object.hasOwn(schema, 'default') ? '使用默认值' : '未提供'" value="missing" />
        <ElOption label="填写值" value="value" />
        <ElOption v-if="nullableField(schema)" label="空值（null）" value="null" />
      </ElSelect>
    </div>
    <p v-if="schema.description" :id="`${controlId}-help`" class="help">{{ schema.description }}</p>
    <template v-if="root || mode === 'value' || (direct && mode === 'missing')">
      <div v-if="type === 'object'" class="object-fields">
        <SchemaValueInput v-for="(field, name) in schema.properties" :key="name" :schema="field" :label="direct ? String(name) : field.title || String(name)" :path="childPath(String(name))"
          :required="schema.required?.includes(String(name))" :model-value="objectValue[String(name)]" :errors="errors" :direct="direct" @update:model-value="setField(String(name), $event)" />
        <p v-if="!Object.keys(schema.properties || {}).length" class="help">无需填写字段。</p>
      </div>
      <div v-else-if="type === 'array'" class="array-fields">
        <div v-for="(item, index) in arrayValue" :key="index" class="array-item">
          <SchemaValueInput :schema="schema.items!" :label="`第 ${index + 1} 项`" :path="`${path}/${index}`" :model-value="item" :errors="errors" :direct="direct" @update:model-value="setItem(index, $event)" />
          <ElButton :aria-label="`删除${label}第 ${index + 1} 项`" @click="emit('update:modelValue', arrayValue.filter((_, i) => i !== index))">删除</ElButton>
        </div>
        <ElButton :disabled="arrayValue.length >= Math.min(schema.maxItems ?? 1000, 1000)" @click="emit('update:modelValue', [...arrayValue, seedValue(schema.items!)])">添加{{ label }}项</ElButton>
      </div>
      <ElSelect v-field-aria="fieldAria" v-else-if="schema.enum" :id="controlId" :aria-label="label" :model-value="enumIndex" placeholder="选择允许值" @update:model-value="emit('update:modelValue', schema.enum![Number($event)])">
        <ElOption v-for="(option, index) in schema.enum" :key="index" :label="String(option)" :value="index" />
      </ElSelect>
      <ElSelect v-field-aria="fieldAria" v-else-if="direct && type === 'boolean'" :id="controlId" :aria-label="label" :model-value="typeof modelValue === 'boolean' ? modelValue : undefined" placeholder="请选择" @update:model-value="emit('update:modelValue', $event)">
        <ElOption label="是（true）" :value="true" /><ElOption label="否（false）" :value="false" />
      </ElSelect>
      <ElSwitch v-field-aria="fieldAria" v-else-if="type === 'boolean'" :id="controlId" :aria-label="label" :model-value="modelValue === true" active-text="是" inactive-text="否" @update:model-value="emit('update:modelValue', $event)" />
      <ElInputNumber v-field-aria="fieldAria" v-else-if="type === 'number' || type === 'integer'" :id="controlId" :aria-label="label" :model-value="typeof modelValue === 'number' ? modelValue : undefined" :precision="type === 'integer' ? 0 : undefined" :min="schema.minimum" :max="schema.maximum" @update:model-value="emit('update:modelValue', $event)" />
      <ElInput v-else v-bind="fieldAria" :id="controlId" :aria-label="label" :model-value="typeof modelValue === 'string' ? modelValue : ''" :type="schema['x-sensitive'] ? 'password' : 'text'" :placeholder="placeholder" :show-password="schema['x-sensitive']" @update:model-value="emit('update:modelValue', $event)" />
    </template>
    <p v-else-if="mode === 'missing' && Object.hasOwn(schema, 'default')" class="help">默认值：{{ schema['x-sensitive'] ? '已设置' : JSON.stringify(schema.default) }}</p>
    <p v-if="error" :id="`${controlId}-error`" class="field-error" role="alert">{{ error }}</p>
  </div>
</template>
<script setup lang="ts">
import { computed, useId, type Directive } from 'vue'
import { fieldType, typeLabels, nullableField, seedValue, isObject, fieldErrorText, type FieldSchema, type FieldViolation } from '@/types/engine/field-schema'
const props = withDefaults(defineProps<{ schema: FieldSchema; modelValue: unknown; label: string; path?: string; root?: boolean; direct?: boolean; required?: boolean; errors?: FieldViolation[] }>(), { path: '$', errors: () => [] })
const emit = defineEmits<{ 'update:modelValue': [value: unknown] }>()
function childPath(name: string) { return `${props.path}/${name.replace(/~/g, '~0').replace(/\//g, '~1')}` }
const controlId = useId()
const type = computed(() => fieldType(props.schema))
const composite = computed(() => type.value === 'object' || type.value === 'array')
const mode = computed(() => props.modelValue === undefined ? 'missing' : props.modelValue === null ? 'null' : 'value')
const objectValue = computed(() => isObject(props.modelValue) ? props.modelValue : {})
const arrayValue = computed(() => Array.isArray(props.modelValue) ? props.modelValue as unknown[] : [])
const enumIndex = computed(() => props.schema.enum?.findIndex(value => value === props.modelValue))
const error = computed(() => { const issue = props.errors.find(v => v.path === props.path); return issue ? fieldErrorText[issue.code] || issue.code : '' })
const fieldAria = computed(() => ({
  'aria-invalid': !!error.value,
  'aria-required': !!props.required,
  'aria-describedby': [props.schema.description ? `${controlId}-help` : '', error.value ? `${controlId}-error` : ''].filter(Boolean).join(' ') || undefined
}))
// Element Plus select, switch and number controls do not forward these attributes to their input.
// A local directive updates the actual focus target after each render, including error removal.
const vFieldAria: Directive<HTMLElement, Record<string, string | boolean | undefined>> = (element, { value }) => {
  const input = element.querySelector('input')
  for (const [name, attribute] of Object.entries(value)) {
    if (attribute === undefined) input?.removeAttribute(name)
    else input?.setAttribute(name, String(attribute))
  }
}
const placeholder = computed(() => props.schema.format === 'date' ? '2026-12-06' : props.schema.format === 'date-time' ? '2026-12-06T10:00:00+08:00' : props.schema.format === 'decimal' ? '使用文本保留小数精度，如 123.45' : '')
function changeMode(value: string) { emit('update:modelValue', value === 'missing' ? undefined : value === 'null' ? null : seedValue(props.schema)) }
function setField(name: string, value: unknown) { const next = { ...objectValue.value }; if (value === undefined) delete next[name]; else next[name] = value; emit('update:modelValue', next) }
function setItem(index: number, value: unknown) { const next = [...arrayValue.value]; if (value === undefined) next.splice(index, 1); else next[index] = value; emit('update:modelValue', next) }
</script>
<style scoped>
.schema-value { display: flex; flex-direction: column; gap: 8px; min-width: 0; }
.field-heading { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
label { font-weight: 550; overflow-wrap: anywhere; }
.mode { width: 144px; }
.object-fields, .array-fields { display: flex; flex-direction: column; gap: 20px; }
.array-item { display: flex; gap: 12px; align-items: flex-start; }
.array-item > .schema-value { flex: 1; }
.help, .field-error { margin: 0; font-size: 13px; line-height: 1.6; overflow-wrap: anywhere; }
.help { color: var(--yc-color-text-secondary); }
.field-error { color: var(--el-color-danger); }
.field-type { display: block; font-size: 12px; font-weight: normal; color: var(--yc-color-text-secondary); }
.schema-value-direct:not(.schema-value-root) { display: grid; grid-template-columns: minmax(100px, 32%) minmax(0, 1fr); gap: 8px 16px; align-items: start; }
.schema-value-direct > .field-heading { grid-column: 1; grid-row: 1; align-items: flex-start; flex-direction: column; gap: 4px; }
.schema-value-direct > :not(.field-heading) { grid-column: 2; min-width: 0; }
.schema-value-direct > .help { grid-row: 2; }
.schema-value-direct > .el-input-number { width: 100%; }
.schema-value-direct .mode { max-width: 100%; }
.schema-value-direct.schema-value-composite { display: flex; }
@media (max-width: 480px) { .schema-value-direct:not(.schema-value-root) { display: flex; } .schema-value-direct > .field-heading { flex-direction: row; align-items: center; } }
</style>
