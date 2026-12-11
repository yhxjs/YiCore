<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <section class="decision-table-editor" aria-label="决策表规则">
    <header class="decision-table-header">
      <div><h2>决策表</h2><span>{{ policyHelp }}</span></div>
      <ElFormItem label="命中策略" class="decision-hit-policy">
        <ElSelect :model-value="modelValue.hitPolicy" :disabled="disabled" aria-label="决策表命中策略" @update:model-value="setHitPolicy(String($event))">
          <ElOption label="首条命中" value="FIRST_MATCH" />
          <ElOption label="唯一命中" value="UNIQUE" />
          <ElOption label="全部收集" value="ALL_COLLECT" />
        </ElSelect>
      </ElFormItem>
    </header>
    <ElAlert v-if="overlaps.length" :title="overlapLabel" :type="modelValue.hitPolicy === 'UNIQUE' ? 'error' : 'warning'" :closable="false" />

    <div class="decision-table-columns">
      <section aria-labelledby="decision-inputs-title">
        <div class="decision-table-subheading">
          <h3 id="decision-inputs-title">输入字段</h3>
          <ElButton :disabled="disabled || modelValue.inputColumns.length >= 16" @click="addColumn('input')">
            <ElIcon><Plus /></ElIcon>添加字段
          </ElButton>
        </div>
        <div v-for="(column, index) in modelValue.inputColumns" :key="`input-${index}`" class="decision-field-row">
          <ElInput :model-value="column.key" :disabled="disabled" aria-label="输入字段编码" placeholder="字段编码" maxlength="64" @update:model-value="patchColumn('input', index, { key: $event })" />
          <ElInput :model-value="column.label" :disabled="disabled" aria-label="输入字段名称" placeholder="显示名称" maxlength="128" @update:model-value="patchColumn('input', index, { label: $event })" />
          <ElSelect :model-value="column.type" :disabled="disabled" aria-label="输入字段类型" @update:model-value="setColumnType('input', index, $event)">
            <ElOption v-for="type in fieldTypes" :key="type.value" :label="type.label" :value="type.value" />
          </ElSelect>
          <ElSwitch :model-value="column.sensitive" :disabled="disabled" inline-prompt active-text="敏感" inactive-text="公开" :aria-label="`输入字段 ${column.label || column.key} 敏感`" @update:model-value="setSensitive('input', index, $event)" />
          <ElButton :disabled="disabled" text type="danger" :aria-label="`删除输入字段 ${column.label || column.key}`" title="删除输入字段" @click="removeColumn('input', index)"><ElIcon><Delete /></ElIcon></ElButton>
        </div>
        <p v-if="!modelValue.inputColumns.length" class="decision-table-empty">不需要判断输入时，只配置默认结果即可。</p>
      </section>

      <section aria-labelledby="decision-outputs-title">
        <div class="decision-table-subheading">
          <h3 id="decision-outputs-title">输出字段</h3>
          <ElButton :disabled="disabled || modelValue.outputColumns.length >= 16" @click="addColumn('output')">
            <ElIcon><Plus /></ElIcon>添加字段
          </ElButton>
        </div>
        <div v-for="(column, index) in modelValue.outputColumns" :key="`output-${index}`" class="decision-field-row">
          <ElInput :model-value="column.key" :disabled="disabled" aria-label="输出字段编码" placeholder="字段编码" maxlength="64" @update:model-value="patchColumn('output', index, { key: $event })" />
          <ElInput :model-value="column.label" :disabled="disabled" aria-label="输出字段名称" placeholder="显示名称" maxlength="128" @update:model-value="patchColumn('output', index, { label: $event })" />
          <ElSelect :model-value="column.type" :disabled="disabled" aria-label="输出字段类型" @update:model-value="setColumnType('output', index, $event)">
            <ElOption v-for="type in fieldTypes" :key="type.value" :label="type.label" :value="type.value" />
          </ElSelect>
          <ElSwitch :model-value="column.sensitive" :disabled="disabled" inline-prompt active-text="敏感" inactive-text="公开" :aria-label="`输出字段 ${column.label || column.key} 敏感`" @update:model-value="setSensitive('output', index, $event)" />
          <ElButton :disabled="disabled" text type="danger" :aria-label="`删除输出字段 ${column.label || column.key}`" title="删除输出字段" @click="removeColumn('output', index)"><ElIcon><Delete /></ElIcon></ElButton>
        </div>
        <p v-if="!modelValue.outputColumns.length" class="decision-table-empty">添加至少一个输出字段。</p>
      </section>
    </div>

    <div class="decision-table-subheading decision-rules-heading">
      <div><h3>规则</h3><span>{{ modelValue.rules.length }} / {{ MAX_DECISION_TABLE_RULES }}</span></div>
      <ElButton :disabled="disabled || modelValue.rules.length >= MAX_DECISION_TABLE_RULES" @click="addRule"><ElIcon><Plus /></ElIcon>添加规则</ElButton>
    </div>
    <p v-if="error" class="decision-table-error" role="alert">{{ error }}</p>
    <div class="decision-table-grid-wrap">
      <table class="decision-table-grid">
        <thead>
          <tr>
            <th class="decision-rule-order">顺序</th>
            <th v-for="(column, index) in modelValue.inputColumns" :key="`condition-${index}-${column.key}`">{{ column.label || column.key }} · 条件</th>
            <th v-for="(column, index) in modelValue.outputColumns" :key="`result-${index}-${column.key}`">{{ column.label || column.key }} · 输出</th>
            <th>命中解释</th>
            <th class="decision-rule-actions">操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(rule, rowIndex) in modelValue.rules" :key="rule.ruleId">
            <th scope="row" class="decision-rule-order"><span>{{ rowIndex + 1 }}</span><code>{{ rule.ruleId }}</code></th>
            <td v-for="(column, columnIndex) in modelValue.inputColumns" :key="`condition-${columnIndex}-${column.key}`">
              <div class="decision-condition-cell">
                <ElSelect :model-value="rule.conditions[column.key]?.operator ?? 'ANY'" :disabled="disabled" :aria-label="`规则 ${rowIndex + 1} ${column.label || column.key} 条件`" @update:model-value="setOperator(rowIndex, column, String($event))">
                  <ElOption label="不限" value="ANY" />
                  <ElOption v-for="operator in operators(column.type)" :key="operator.value" :label="operator.label" :value="operator.value" />
                </ElSelect>
                <template v-if="rule.conditions[column.key]">
                  <ElInput v-if="column.type === 'string'" :model-value="String(rule.conditions[column.key]?.value ?? '')" :disabled="disabled" :aria-label="`规则 ${rowIndex + 1} ${column.label || column.key} 比较值`" @update:model-value="setConditionValue(rowIndex, column.key, $event)" />
                  <ElInputNumber v-else-if="column.type === 'integer' || column.type === 'number'" :model-value="Number(rule.conditions[column.key]?.value ?? 0)" :disabled="disabled" :step="column.type === 'integer' ? 1 : 0.1" :precision="column.type === 'integer' ? 0 : undefined" :aria-label="`规则 ${rowIndex + 1} ${column.label || column.key} 比较值`" @update:model-value="setConditionValue(rowIndex, column.key, $event ?? 0)" />
                  <ElSwitch v-else :model-value="Boolean(rule.conditions[column.key]?.value)" :disabled="disabled" :aria-label="`规则 ${rowIndex + 1} ${column.label || column.key} 比较值`" @update:model-value="setConditionValue(rowIndex, column.key, $event)" />
                </template>
              </div>
            </td>
            <td v-for="(column, columnIndex) in modelValue.outputColumns" :key="`output-${columnIndex}-${column.key}`">
              <ElInput v-if="column.type === 'string'" :model-value="String(rule.outputs[column.key] ?? '')" :disabled="disabled" :aria-label="`规则 ${rowIndex + 1} ${column.label || column.key} 输出`" @update:model-value="setOutput(rowIndex, column.key, $event)" />
              <ElInputNumber v-else-if="column.type === 'integer' || column.type === 'number'" :model-value="Number(rule.outputs[column.key] ?? 0)" :disabled="disabled" :step="column.type === 'integer' ? 1 : 0.1" :precision="column.type === 'integer' ? 0 : undefined" :aria-label="`规则 ${rowIndex + 1} ${column.label || column.key} 输出`" @update:model-value="setOutput(rowIndex, column.key, $event ?? 0)" />
              <ElSwitch v-else :model-value="Boolean(rule.outputs[column.key])" :disabled="disabled" :aria-label="`规则 ${rowIndex + 1} ${column.label || column.key} 输出`" @update:model-value="setOutput(rowIndex, column.key, $event)" />
            </td>
            <td class="decision-rule-explanation">
              <ElInput :model-value="rule.resultCode" :disabled="disabled" aria-label="规则结果码" placeholder="结果码" maxlength="64" @update:model-value="setRuleField(rowIndex, 'resultCode', $event)" />
              <ElInput :model-value="rule.reason" :disabled="disabled" aria-label="命中原因" placeholder="命中原因" maxlength="256" @update:model-value="setRuleField(rowIndex, 'reason', $event)" />
            </td>
            <td class="decision-rule-actions">
              <ElButton text :disabled="disabled || rowIndex === 0" :aria-label="`规则 ${rowIndex + 1} 上移`" title="提高规则优先级" @click="moveRule(rowIndex, -1)"><ElIcon><Top /></ElIcon></ElButton>
              <ElButton text :disabled="disabled || rowIndex === modelValue.rules.length - 1" :aria-label="`规则 ${rowIndex + 1} 下移`" title="降低规则优先级" @click="moveRule(rowIndex, 1)"><ElIcon><Bottom /></ElIcon></ElButton>
              <ElButton text type="danger" :disabled="disabled" :aria-label="`删除规则 ${rowIndex + 1}`" title="删除规则" @click="removeRule(rowIndex)"><ElIcon><Delete /></ElIcon></ElButton>
            </td>
          </tr>
          <tr v-if="!modelValue.rules.length"><td :colspan="columnCount" class="decision-table-empty">暂无规则</td></tr>
        </tbody>
        <tfoot v-if="modelValue.outputColumns.length">
          <tr v-if="modelValue.hitPolicy !== 'ALL_COLLECT'">
            <th scope="row" class="decision-rule-order">默认</th>
            <td v-for="(column, index) in modelValue.inputColumns" :key="`default-condition-${index}-${column.key}`" class="decision-default-note">未命中前序规则</td>
            <td v-for="(column, index) in modelValue.outputColumns" :key="`default-output-${index}-${column.key}`">
              <ElInput v-if="column.type === 'string'" :model-value="String(modelValue.defaultOutputs[column.key] ?? '')" :disabled="disabled" :aria-label="`默认结果 ${column.label || column.key}`" @update:model-value="setDefaultOutput(column.key, $event)" />
              <ElInputNumber v-else-if="column.type === 'integer' || column.type === 'number'" :model-value="Number(modelValue.defaultOutputs[column.key] ?? 0)" :disabled="disabled" :step="column.type === 'integer' ? 1 : 0.1" :precision="column.type === 'integer' ? 0 : undefined" :aria-label="`默认结果 ${column.label || column.key}`" @update:model-value="setDefaultOutput(column.key, $event ?? 0)" />
              <ElSwitch v-else :model-value="Boolean(modelValue.defaultOutputs[column.key])" :disabled="disabled" :aria-label="`默认结果 ${column.label || column.key}`" @update:model-value="setDefaultOutput(column.key, $event)" />
            </td>
            <td class="decision-rule-explanation">未命中时返回默认结果</td>
            <td class="decision-rule-actions">兜底结果</td>
          </tr>
          <tr v-else><td :colspan="columnCount" class="decision-default-note">未命中时返回空集合。</td></tr>
        </tfoot>
      </table>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { Bottom, Delete, Plus, Top } from '@element-plus/icons-vue'
import type { FieldType } from '@/types/engine/field-schema'
import { createDecisionTableRule, findDecisionTableOverlaps, MAX_DECISION_TABLE_RULES, validateDecisionTable, type DecisionTableColumn, type DecisionTableCondition, type DecisionTableDefinition } from './decision-table'

const props = defineProps<{ modelValue: DecisionTableDefinition; disabled: boolean }>()
const emit = defineEmits<{ 'update:modelValue': [value: DecisionTableDefinition] }>()
const fieldTypes: { value: Exclude<FieldType, 'object' | 'array'>; label: string }[] = [
  { value: 'string', label: '文本' }, { value: 'integer', label: '整数' },
  { value: 'number', label: '数值' }, { value: 'boolean', label: '布尔' }
]
const error = computed(() => validateDecisionTable(props.modelValue))
const overlaps = computed(() => findDecisionTableOverlaps(props.modelValue))
const overlapLabel = computed(() => `${overlaps.value.length} 对规则条件可能重叠。${props.modelValue.hitPolicy === 'UNIQUE' ? '唯一命中策略要求零重叠。' : '请检查顺序和预期命中结果。'}`)
const columnCount = computed(() => 3 + props.modelValue.inputColumns.length + props.modelValue.outputColumns.length)
const policyHelp = computed(() => props.modelValue.hitPolicy === 'FIRST_MATCH'
  ? '按优先级顺序匹配，只返回第一条命中的规则。'
  : props.modelValue.hitPolicy === 'UNIQUE'
    ? '最多允许一条规则命中；重叠规则会阻止应用。'
    : '返回所有命中规则的输出；未命中时返回空集合。')

function update(mutator: (next: DecisionTableDefinition) => void) {
  if (props.disabled) return
  const next = structuredClone(props.modelValue)
  mutator(next)
  emit('update:modelValue', next)
}

function addColumn(kind: 'input' | 'output') {
  update(table => {
    const columns = kind === 'input' ? table.inputColumns : table.outputColumns
    const key = `${kind}${columns.length + 1}`
    columns.push({ key, label: `${kind === 'input' ? '输入' : '输出'}字段 ${columns.length + 1}`, type: 'string', sensitive: false })
    table.rules.forEach(rule => {
      if (kind === 'input') rule.conditions[key] = null
      else rule.outputs[key] = ''
    })
    if (kind === 'output') table.defaultOutputs[key] = ''
  })
}

function patchColumn(kind: 'input' | 'output', index: number, patch: Partial<DecisionTableColumn>) {
  update(table => {
    const columns = kind === 'input' ? table.inputColumns : table.outputColumns
    const previous = columns[index]
    if (!previous) return
    const next = { ...previous, ...patch }
    columns[index] = next
    if (patch.key && patch.key !== previous.key) {
      table.rules.forEach(rule => {
        const values = kind === 'input' ? rule.conditions : rule.outputs
        if (Object.hasOwn(values, previous.key)) {
          values[next.key] = values[previous.key]!
          delete values[previous.key]
        }
      })
      if (kind === 'output' && Object.hasOwn(table.defaultOutputs, previous.key)) {
        table.defaultOutputs[next.key] = table.defaultOutputs[previous.key]!
        delete table.defaultOutputs[previous.key]
      }
    }
  })
}

function setColumnType(kind: 'input' | 'output', index: number, value: string | number | boolean) {
  const type = String(value) as DecisionTableColumn['type']
  update(table => {
    const columns = kind === 'input' ? table.inputColumns : table.outputColumns
    const column = columns[index]
    if (!column) return
    column.type = type
    table.rules.forEach(rule => {
      if (kind === 'input' && rule.conditions[column.key]) rule.conditions[column.key] = { operator: 'EQ', value: defaultValue(type) }
      if (kind === 'output') rule.outputs[column.key] = defaultValue(type)
    })
    if (kind === 'output') table.defaultOutputs[column.key] = defaultValue(type)
  })
}

function setSensitive(kind: 'input' | 'output', index: number, value: string | number | boolean) {
  patchColumn(kind, index, { sensitive: value === true })
}

function removeColumn(kind: 'input' | 'output', index: number) {
  update(table => {
    const column = (kind === 'input' ? table.inputColumns : table.outputColumns).splice(index, 1)[0]
    if (!column) return
    table.rules.forEach(rule => {
      if (kind === 'input') delete rule.conditions[column.key]
      else delete rule.outputs[column.key]
    })
    if (kind === 'output') delete table.defaultOutputs[column.key]
  })
}

function addRule() {
  update(table => { table.rules.push(createDecisionTableRule(table)) })
}

function setHitPolicy(value: string) {
  if (!['FIRST_MATCH', 'UNIQUE', 'ALL_COLLECT'].includes(value)) return
  update(table => { table.hitPolicy = value as DecisionTableDefinition['hitPolicy'] })
}

function setRuleField(index: number, field: 'reason' | 'resultCode', value: string) {
  update(table => { if (table.rules[index]) table.rules[index]![field] = value })
}

function setOperator(index: number, column: DecisionTableColumn, operator: string) {
  update(table => {
    const rule = table.rules[index]
    if (!rule) return
    rule.conditions[column.key] = operator === 'ANY' ? null : {
      operator: operator as DecisionTableCondition['operator'],
      value: rule.conditions[column.key]?.value ?? defaultValue(column.type)
    }
  })
}

function setConditionValue(index: number, key: string, value: string | number | boolean) {
  update(table => {
    const cell = table.rules[index]?.conditions[key]
    if (cell) cell.value = value
  })
}

function setOutput(index: number, key: string, value: string | number | boolean) {
  update(table => { if (table.rules[index]) table.rules[index]!.outputs[key] = value })
}

function setDefaultOutput(key: string, value: string | number | boolean) {
  update(table => { table.defaultOutputs[key] = value })
}

function moveRule(index: number, direction: -1 | 1) {
  update(table => {
    const target = index + direction
    if (target < 0 || target >= table.rules.length) return
    ;[table.rules[index], table.rules[target]] = [table.rules[target]!, table.rules[index]!]
  })
}

function removeRule(index: number) { update(table => { table.rules.splice(index, 1) }) }

function operators(type: DecisionTableColumn['type']) {
  return [
    { value: 'EQ', label: '等于' }, { value: 'NE', label: '不等于' },
    ...(type === 'integer' || type === 'number' ? [
      { value: 'GT', label: '大于' }, { value: 'GE', label: '大于等于' },
      { value: 'LT', label: '小于' }, { value: 'LE', label: '小于等于' }
    ] : [])
  ]
}

function defaultValue(type: DecisionTableColumn['type']): string | number | boolean {
  return type === 'boolean' ? false : type === 'integer' || type === 'number' ? 0 : ''
}
</script>

<style scoped>
.decision-table-editor { display: flex; min-width: 0; flex-direction: column; gap: 16px; padding: 16px; }
.decision-table-header, .decision-table-subheading, .decision-rules-heading > div { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.decision-table-header > div { display: flex; min-width: 0; flex-direction: column; gap: 4px; }
.decision-hit-policy { width: 180px; margin: 0; }
.decision-table-header h2, .decision-table-subheading h3 { margin: 0; color: var(--yc-color-text); font-size: 15px; font-weight: 650; }
.decision-table-header span, .decision-rules-heading > div > span { color: var(--yc-color-text-secondary); font-size: 12px; }
.decision-table-columns { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 20px; }
.decision-table-columns > section { min-width: 0; }
.decision-table-subheading { min-height: 36px; margin-bottom: 8px; }
.decision-field-row { display: grid; grid-template-columns: minmax(110px, 1fr) minmax(110px, 1fr) 130px 72px 32px; gap: 8px; margin-top: 8px; }
.decision-table-empty { padding: 16px; color: var(--yc-color-text-secondary); text-align: center; }
.decision-rules-heading { margin-top: 4px; }
.decision-table-error { margin: 0; color: var(--yc-color-danger); font-size: 13px; }
.decision-table-grid-wrap { min-width: 0; overflow: auto; border: 1px solid var(--yc-color-border); }
.decision-table-grid { width: 100%; min-width: 760px; border-collapse: collapse; table-layout: fixed; }
.decision-table-grid th, .decision-table-grid td { min-width: 160px; padding: 8px; border-bottom: 1px solid var(--yc-color-border); text-align: left; vertical-align: middle; }
.decision-table-grid thead th { background: var(--yc-color-surface-secondary); color: var(--yc-color-text-secondary); font-size: 12px; font-weight: 600; }
.decision-table-grid tbody tr:last-child > * { border-bottom: 0; }
.decision-table-grid tfoot { background: var(--yc-color-surface-secondary); }
.decision-table-grid .decision-default-note { color: var(--yc-color-text-secondary); font-size: 12px; }
.decision-table-grid .decision-rule-order { width: 110px; min-width: 110px; color: var(--yc-color-text-secondary); text-align: center; }
.decision-rule-order span, .decision-rule-order code { display: block; }
.decision-rule-order code { margin-top: 4px; font-size: 10px; font-weight: 400; overflow-wrap: anywhere; }
.decision-rule-explanation { display: flex; flex-direction: column; gap: 6px; }
.decision-rule-explanation :deep(.el-input) { width: 100%; }
.decision-table-grid .decision-rule-actions { width: 124px; min-width: 124px; white-space: nowrap; }
.decision-condition-cell { display: flex; min-width: 0; flex-direction: column; gap: 6px; }
.decision-condition-cell > :deep(.el-input-number) { width: 100%; }
.decision-table-grid td > :deep(.el-input-number) { width: 100%; }
@media (max-width: 850px) { .decision-table-columns { grid-template-columns: 1fr; gap: 10px; } }
@media (max-width: 767px) {
  .decision-table-editor { padding: 10px; }
  .decision-table-header { align-items: flex-start; flex-direction: column; }
  .decision-hit-policy { width: 100%; }
  .decision-field-row { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
</style>
