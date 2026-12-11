<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div class="transform-editor">
    <span class="processing-label">处理操作</span>
    <div v-for="(step, index) in modelValue" :key="index" class="transform-step">
      <div class="step-heading"><span>{{ index + 1 }}. {{ labels[step.function] }}</span><div><ElButton link :disabled="index === 0" :aria-label="`上移处理步骤 ${index + 1}`" @click="move(index, -1)">上移</ElButton><ElButton link :disabled="index === modelValue.length - 1" :aria-label="`下移处理步骤 ${index + 1}`" @click="move(index, 1)">下移</ElButton><ElButton link type="danger" :aria-label="`删除处理步骤 ${index + 1}`" @click="emit('update:modelValue', modelValue.filter((_, i) => i !== index))">删除</ElButton></div></div>
      <template v-if="step.function === 'JSON_GET'">
        <ElInput :model-value="step.path" :aria-label="`${label}JSON 路径`" placeholder="如 /data/items/0/price" maxlength="2048" @update:model-value="patch(index, { path: $event })" />
        <p class="help">用 / 分隔字段，数组下标从 0 开始；留空读取整个 JSON。路径不存在或类型不符会报错。</p>
        <span class="processing-label">取值结果类型</span>
        <SchemaDefinitionEditor :model-value="step.schema ?? { type: 'string' }" :label="`${label}JSON 取值结果`" compact @update:model-value="patch(index, { schema: $event })" />
      </template>
      <template v-else-if="arithmeticFunctions.includes(step.function)">
        <span class="processing-label">{{ operandLabels[step.function] }}</span>
        <FlowBindingEditor :model-value="step.operand" :schema="{ type: 'number' }" :label="`${label}第${index + 1}步运算参数`" :sources="sources" :allow-processing="false" @update:model-value="patch(index, { operand: $event })" />
        <p v-if="step.function === 'DIVIDE'" class="help">除数不能为 0；结果保留最多 12 位小数，四舍五入。</p>
      </template>
      <SchemaValueInput v-else-if="step.function === 'NULL_DEFAULT'" :schema="transformedSchema(schema, modelValue.slice(0, index))" :label="`${label}空值替代值`" :model-value="step.value" @update:model-value="patch(index, { value: $event })" />
      <ElSelect v-else-if="step.function === 'DATE_ISO'" :model-value="step.format" :aria-label="`${label}原日期格式`" placeholder="选择来源日期格式" @update:model-value="patch(index, { format: $event })"><ElOption v-for="format in dateFormats" :key="format" :label="format" :value="format" /></ElSelect>
      <ElInputNumber v-else-if="step.function === 'ROUND'" :model-value="step.digits" :min="0" :max="12" :aria-label="`${label}小数位数`" @update:model-value="patch(index, { digits: $event })" />
      <ElInput v-else-if="step.function === 'MATCHES'" :model-value="step.pattern" :aria-label="`${label}匹配格式`" placeholder="正则格式，如 [A-Z]{2}[0-9]{6}" maxlength="1024" @update:model-value="patch(index, { pattern: $event })" />
      <p v-else-if="step.function === 'DATETIME_UTC'" class="help">来源必须包含时区，如 2026-12-06T10:00:00+08:00，输出为 UTC。</p>
      <p v-else-if="step.function === 'DECIMAL_TEXT'" class="help">以文本保留十进制精度，适合金额或较长数字。</p>
    </div>
    <ElSelect v-if="modelValue.length < 16" :model-value="undefined" :aria-label="`${label}添加处理`" placeholder="选择操作，可输入名称搜索" filterable :disabled="disabled" @update:model-value="add"><ElOptionGroup v-for="group in groups" :key="group.label" :label="group.label"><ElOption v-for="code in group.functions" :key="code" :value="code" :label="labels[code]" :disabled="!acceptsTransform(transformedSchema(schema, modelValue), code)" /></ElOptionGroup></ElSelect>
    <p v-if="disabled" class="help">先选择来源，再添加处理操作。</p>
    <p v-if="modelValue.length" class="help">按顺序处理来源值。格式不符会报错；空值会保留，除非配置了空值替代。</p>
  </div>
</template>
<script setup lang="ts">
import type { FlowTransform, FlowTransformFunction } from '@/types/engine/business-flow'
import type { FieldSchema } from '@/types/engine/field-schema'
import { seedValue } from '@/types/engine/field-schema'
import SchemaValueInput from '@/components/schema/SchemaValueInput.vue'
import SchemaDefinitionEditor from '@/components/schema/SchemaDefinitionEditor.vue'
import FlowBindingEditor from './FlowBindingEditor.vue'
import { clone, type SourceField } from './flow-model'
import { acceptsTransform, arithmeticFunctions, transformedSchema } from './flow-transforms'
const props = defineProps<{ modelValue: FlowTransform[]; schema: FieldSchema; targetSchema: FieldSchema; label: string; sources: SourceField[]; disabled?: boolean }>()
const emit = defineEmits<{ 'update:modelValue': [value: FlowTransform[]] }>()
const labels: Record<FlowTransformFunction, string> = { JSON_GET: 'JSON 取值', ADD: '加法', SUBTRACT: '减法', MULTIPLY: '乘法', DIVIDE: '除法', MODULO: '取余', TRIM: '去除首尾空白', UPPER: '转大写', LOWER: '转小写', EMPTY_TO_NULL: '空文本转空值', NULL_DEFAULT: '空值替代', TO_STRING: '转文本', TO_NUMBER: '转数值', TO_INTEGER: '转整数', TO_BOOLEAN: '转布尔值', DECIMAL_TEXT: '标准化精确小数文本', DATE_ISO: '标准化日期', DATETIME_UTC: '日期时间转 UTC', ROUND: '四舍五入', MATCHES: '校验文本格式' }
const operandLabels: Partial<Record<FlowTransformFunction, string>> = { ADD: '加数', SUBTRACT: '减数', MULTIPLY: '乘数', DIVIDE: '除数', MODULO: '除数' }
const groups: { label: string; functions: FlowTransformFunction[] }[] = [
  { label: 'JSON', functions: ['JSON_GET'] }, { label: '数值运算', functions: [...arithmeticFunctions, 'ROUND'] },
  { label: '文本清洗', functions: ['TRIM', 'UPPER', 'LOWER', 'EMPTY_TO_NULL', 'NULL_DEFAULT', 'MATCHES'] },
  { label: '类型转换', functions: ['TO_STRING', 'TO_NUMBER', 'TO_INTEGER', 'TO_BOOLEAN', 'DECIMAL_TEXT'] },
  { label: '日期处理', functions: ['DATE_ISO', 'DATETIME_UTC'] }
]
const dateFormats = ['yyyy-MM-dd', 'yyyy/MM/dd', 'yyyyMMdd', 'dd/MM/yyyy', 'MM/dd/yyyy']
function add(fn: FlowTransformFunction) { emit('update:modelValue', [...props.modelValue, { function: fn, version: 1, ...(fn === 'JSON_GET' ? { path: '', schema: clone(props.targetSchema) } : arithmeticFunctions.includes(fn) ? { operand: { kind: 'CONSTANT' as const, value: ['MULTIPLY', 'DIVIDE', 'MODULO'].includes(fn) ? 1 : 0 } } : fn === 'NULL_DEFAULT' ? { value: seedValue(transformedSchema(props.schema, props.modelValue)) } : fn === 'DATE_ISO' ? { format: dateFormats[0] } : fn === 'ROUND' ? { digits: 2 } : fn === 'MATCHES' ? { pattern: '' } : {}) }]) }
function patch(index: number, patch: Partial<FlowTransform>) { emit('update:modelValue', props.modelValue.map((step, i) => i === index ? { ...step, ...patch } : step)) }
function move(index: number, delta: number) { const steps = [...props.modelValue]; const step = steps[index]!, target = index + delta; steps[index] = steps[target]!; steps[target] = step; emit('update:modelValue', steps) }
</script>
<style scoped>
.transform-editor { display: flex; flex-direction: column; gap: 8px; }
.processing-label { font-size: 13px; font-weight: 550; }
.transform-step { border: 1px solid var(--yc-color-border); border-radius: 6px; padding: 10px; }
.step-heading { display: flex; flex-wrap: wrap; gap: 8px; justify-content: space-between; align-items: center; font-size: 13px; }
.help { margin: 6px 0; color: var(--yc-color-text-secondary); font-size: 12px; line-height: 1.6; }
</style>
