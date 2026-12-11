<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div class="condition-editor">
    <ElSelect :model-value="modelValue.logic" aria-label="条件组合方式" placeholder="选择条件组合" @update:model-value="setLogic">
      <ElOption label="字段比较" value="RULE" /><ElOption label="全部满足" value="AND" /><ElOption label="任一满足" value="OR" /><ElOption label="取反" value="NOT" />
    </ElSelect>
    <template v-if="modelValue.logic === 'RULE'">
      <ElSelect :model-value="leftKey" aria-label="判断字段" placeholder="选择判断字段" filterable @update:model-value="setLeft">
        <ElOption v-for="source in sources" :key="source.key" :label="source.label" :value="source.key" />
      </ElSelect>
      <ElSelect :model-value="modelValue.operator" aria-label="比较方式" placeholder="选择比较方式" @update:model-value="emit('update:modelValue', { ...modelValue, operator: $event })">
        <ElOption v-for="(label, value) in operators" :key="value" :label="label" :value="value" />
      </ElSelect>
      <FlowBindingEditor v-if="!unary" :schema="left?.schema ?? { type: 'string' }" label="比较值" :model-value="modelValue.right" :sources="sources" :allow-fallback="false" :allow-processing="false" @update:model-value="emit('update:modelValue', { ...modelValue, right: $event })" />
    </template>
    <template v-else>
      <fieldset v-for="(condition, index) in modelValue.children" :key="index"><legend>条件 {{ index + 1 }}</legend>
        <FlowConditionEditor :model-value="condition" :sources="sources" :depth="depth + 1" @update:model-value="setChild(index, $event)" />
        <ElButton v-if="modelValue.logic !== 'NOT'" link type="danger" @click="remove(index)">移除此条件</ElButton>
      </fieldset>
      <ElButton v-if="modelValue.logic !== 'NOT'" :disabled="depth >= 14 || (modelValue.children?.length ?? 0) >= 20" @click="emit('update:modelValue', { ...modelValue, children: [...modelValue.children ?? [], { logic: 'RULE', operator: 'EQ' }] })">添加条件</ElButton>
    </template>
  </div>
</template>
<script setup lang="ts">
import { computed } from 'vue'
import type { FlowCondition } from '@/types/engine/business-flow'
import type { SourceField } from './flow-model'
import FlowBindingEditor from './FlowBindingEditor.vue'
import { fieldType } from '@/types/engine/field-schema'
const props = withDefaults(defineProps<{ modelValue: FlowCondition; sources: SourceField[]; depth?: number }>(), { depth: 0 })
const emit = defineEmits<{ 'update:modelValue': [value: FlowCondition] }>()
const operatorLabels = { EQ: '等于', NE: '不等于', GT: '大于', GE: '大于等于', LT: '小于', LE: '小于等于', CONTAINS: '包含文本', STARTS_WITH: '开头是', ENDS_WITH: '结尾是', IS_NULL: '为空值', NOT_NULL: '不是空值', EMPTY: '为空内容', NOT_EMPTY: '不是空内容' }
const left = computed(() => props.sources.find(s => s.binding.kind === props.modelValue.left?.kind && s.binding.nodeId === props.modelValue.left?.nodeId && JSON.stringify(s.binding.path) === JSON.stringify(props.modelValue.left?.path ?? [])))
const leftKey = computed(() => left.value?.key)
const operators = computed(() => Object.fromEntries(Object.entries(operatorLabels).filter(([operator]) => {
  const type = left.value ? fieldType(left.value.schema) : 'string'
  if (['GT', 'GE', 'LT', 'LE'].includes(operator)) return ['number', 'integer'].includes(type)
  if (['CONTAINS', 'STARTS_WITH', 'ENDS_WITH'].includes(operator)) return type === 'string'
  if (['EMPTY', 'NOT_EMPTY'].includes(operator)) return ['string', 'object', 'array'].includes(type)
  return true
})))
const unary = computed(() => ['IS_NULL', 'NOT_NULL', 'EMPTY', 'NOT_EMPTY'].includes(props.modelValue.operator ?? ''))
function setLogic(logic: FlowCondition['logic']) { emit('update:modelValue', logic === 'RULE' ? { logic, operator: 'EQ' } : { logic, children: [{ logic: 'RULE', operator: 'EQ' }] }) }
function setLeft(key: string) { emit('update:modelValue', { ...props.modelValue, left: props.sources.find(s => s.key === key)?.binding, operator: 'EQ', right: undefined }) }
function setChild(index: number, child: FlowCondition) { emit('update:modelValue', { ...props.modelValue, children: props.modelValue.children!.map((c, i) => i === index ? child : c) }) }
function remove(index: number) { emit('update:modelValue', { ...props.modelValue, children: props.modelValue.children!.filter((_, i) => i !== index) }) }
</script>
<style scoped>
.condition-editor { display: flex; flex-direction: column; gap: 12px; min-width: 0; }
fieldset { border: 1px solid var(--yc-color-border); min-width: 0; padding: 12px; margin: 0; }
</style>
