/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { z } from 'zod'
import { emptyObjectSchema } from '@/types/engine/field-schema'
import type { BusinessFlowDocument, BusinessFlowNode } from '@/types/engine/business-flow'

const MARKER = 'YICORE_DECISION_TABLE_V1'
export const MAX_DECISION_TABLE_RULES = 98
const scalarType = z.enum(['string', 'integer', 'number', 'boolean'])
const value = z.union([z.string(), z.number().finite(), z.boolean(), z.null()])
const storedColumn = z.object({ key: z.string(), label: z.string(), type: scalarType, sensitive: z.boolean().optional() }).strict()
const storedCondition = z.object({ operator: z.enum(['EQ', 'NE', 'GT', 'GE', 'LT', 'LE']), value }).strict()
const storedTable = z.object({
  marker: z.literal(MARKER),
  inputColumns: z.array(storedColumn).max(16),
  outputColumns: z.array(storedColumn).max(16),
  defaultOutputs: z.record(z.string(), value),
  hitPolicy: z.enum(['FIRST_MATCH', 'UNIQUE', 'ALL_COLLECT']).optional(),
  rules: z.array(z.object({
    ruleId: z.string().optional(),
    conditions: z.record(z.string(), storedCondition.nullable()),
    outputs: z.record(z.string(), value),
    reason: z.string().optional(),
    resultCode: z.string().optional()
  }).strict()).max(MAX_DECISION_TABLE_RULES)
}).strict()

export type DecisionTableColumn = { key: string; label: string; type: z.infer<typeof scalarType>; sensitive: boolean }
export type DecisionTableCondition = z.infer<typeof storedCondition>
export type DecisionTableHitPolicy = 'FIRST_MATCH' | 'UNIQUE' | 'ALL_COLLECT'
export interface DecisionTableRule {
  ruleId: string
  conditions: Record<string, DecisionTableCondition | null>
  outputs: Record<string, string | number | boolean | null>
  reason: string
  resultCode: string
}
export interface DecisionTableDefinition {
  marker: typeof MARKER
  inputColumns: DecisionTableColumn[]
  outputColumns: DecisionTableColumn[]
  defaultOutputs: Record<string, string | number | boolean | null>
  hitPolicy: DecisionTableHitPolicy
  rules: DecisionTableRule[]
}

export interface DecisionTableOverlap { firstRuleId: string; secondRuleId: string; firstIndex: number; secondIndex: number }

export function emptyDecisionTable(): DecisionTableDefinition {
  return {
    marker: MARKER,
    inputColumns: [],
    outputColumns: [{ key: 'result', label: '判定结果', type: 'string', sensitive: false }],
    defaultOutputs: { result: '' },
    hitPolicy: 'FIRST_MATCH',
    rules: []
  }
}

export function createDecisionTableRule(table: DecisionTableDefinition): DecisionTableRule {
  return {
    ruleId: newRuleId(table.rules.length),
    conditions: Object.fromEntries(table.inputColumns.map(column => [column.key, null])),
    outputs: Object.fromEntries(table.outputColumns.map(column => [column.key, defaultValue(column.type)])),
    reason: '',
    resultCode: ''
  }
}

export function readDecisionTable(document: BusinessFlowDocument): DecisionTableDefinition | null {
  const start = document.nodes.find(node => node.kind === 'START')
  const parsed = storedTable.safeParse(start?.config?.decisionTable)
  if (!parsed.success) return null
  return {
    marker: MARKER,
    inputColumns: parsed.data.inputColumns.map(column => ({ ...column, sensitive: column.sensitive ?? false })),
    outputColumns: parsed.data.outputColumns.map(column => ({ ...column, sensitive: column.sensitive ?? false })),
    defaultOutputs: parsed.data.defaultOutputs,
    hitPolicy: parsed.data.hitPolicy ?? 'FIRST_MATCH',
    rules: parsed.data.rules.map((rule, index) => ({
      ruleId: rule.ruleId || newRuleId(index), conditions: rule.conditions, outputs: rule.outputs,
      reason: rule.reason ?? '', resultCode: rule.resultCode ?? ''
    }))
  }
}

export function compileDecisionTable(previous: BusinessFlowDocument, table: DecisionTableDefinition): BusinessFlowDocument {
  const inputs = schema(table.inputColumns)
  const outputs = table.hitPolicy === 'ALL_COLLECT'
    ? { type: 'array' as const, items: schema(table.outputColumns), maxItems: MAX_DECISION_TABLE_RULES }
    : schema(table.outputColumns)
  const nodeOutput = { type: 'object' as const, properties: { result: outputs }, required: ['result'], additionalProperties: false as const }
  const start: BusinessFlowNode = {
    id: 'start', name: '规则输入', kind: 'START', x: 280, y: 40, inputs: {}, config: { decisionTable: structuredClone(table) }
  }
  const decision: BusinessFlowNode = {
    id: 'decision_table', name: '决策表', kind: 'ATOMIC', x: 280, y: 220, capability: 'decisionTable',
    config: { decisionTable: structuredClone(table) }, inputSchema: inputs, outputSchema: nodeOutput,
    inputs: Object.fromEntries(table.inputColumns.map(column => [column.key, { kind: 'INPUT' as const, path: [column.key] }]))
  }
  const end: BusinessFlowNode = {
    id: 'end', name: '规则输出', kind: 'END', x: 280, y: 400,
    inputs: { result: { kind: 'NODE', nodeId: decision.id, path: ['result'] } }
  }
  return {
    documentVersion: '2.0', inputSchema: inputs, outputSchema: nodeOutput,
    nodes: [start, decision, end],
    edges: [
      { id: 'start_decision', source: start.id, target: decision.id },
      { id: 'decision_end', source: decision.id, target: end.id }
    ],
    limits: previous.limits
  }
}

export function findDecisionTableOverlaps(table: DecisionTableDefinition): DecisionTableOverlap[] {
  const result: DecisionTableOverlap[] = []
  for (let first = 0; first < table.rules.length; first++) {
    for (let second = first + 1; second < table.rules.length; second++) {
      const left = table.rules[first]!, right = table.rules[second]!
      const overlap = table.inputColumns.every(column => constraintsOverlap(
        column.type, left.conditions[column.key] ?? null, right.conditions[column.key] ?? null
      ))
      if (overlap) result.push({ firstRuleId: left.ruleId, secondRuleId: right.ruleId, firstIndex: first, secondIndex: second })
    }
  }
  return result
}

export function validateDecisionTable(table: DecisionTableDefinition): string | null {
  if (table.rules.length > MAX_DECISION_TABLE_RULES) return `决策表最多支持 ${MAX_DECISION_TABLE_RULES} 条规则。`
  if (!table.outputColumns.length) return '至少添加一个输出字段。'
  if (table.inputColumns.length && !table.rules.length) return '至少添加一条规则。'
  if (!table.inputColumns.length && table.rules.length) return '没有输入字段时请配置默认结果。'
  const inputKeys = new Set<string>()
  for (const input of table.inputColumns) {
    if (!validKey(input.key) || inputKeys.has(input.key)) return '输入字段编码无效或重复。'
    inputKeys.add(input.key)
  }
  const outputKeys = new Set<string>()
  for (const output of table.outputColumns) {
    if (!validKey(output.key) || outputKeys.has(output.key)) return '输出字段编码无效或重复。'
    outputKeys.add(output.key)
  }
  if (Object.keys(table.defaultOutputs).some(key => !outputKeys.has(key))
    || table.outputColumns.some(output => !Object.hasOwn(table.defaultOutputs, output.key)
      || !matchesType(table.defaultOutputs[output.key], output.type))) return '默认结果必须包含类型正确的全部输出字段。'
  const ruleIds = new Set<string>()
  for (const rule of table.rules) {
    if (!/^[A-Za-z0-9_-]{1,64}$/.test(rule.ruleId) || ruleIds.has(rule.ruleId)) return '规则编号无效或重复。'
    ruleIds.add(rule.ruleId)
    if (rule.reason.length > 256 || rule.resultCode.length > 64) return '命中原因最多 256 字，结果码最多 64 字。'
    const hasCondition = table.inputColumns.some(input => rule.conditions[input.key] != null)
    if (!hasCondition) return '每条规则至少需要一个条件，未配置条件的规则会匹配所有请求。'
    if (Object.keys(rule.conditions).some(key => !inputKeys.has(key))) return '规则包含未定义的输入字段。'
    if (Object.keys(rule.outputs).some(key => !outputKeys.has(key))
      || table.outputColumns.some(output => !Object.hasOwn(rule.outputs, output.key)
        || !matchesType(rule.outputs[output.key], output.type))) return '每条规则都必须配置类型正确的全部输出字段。'
    for (const input of table.inputColumns) {
      const cell = rule.conditions[input.key]
      if (cell && (!matchesType(cell.value, input.type)
        || ['GT', 'GE', 'LT', 'LE'].includes(cell.operator) && !['integer', 'number'].includes(input.type))) {
        return '规则条件的比较符或比较值与输入字段类型不匹配。'
      }
    }
  }
  if (table.hitPolicy === 'UNIQUE' && findDecisionTableOverlaps(table).length) return '唯一命中策略不允许规则条件重叠。'
  return null
}

function constraintsOverlap(type: DecisionTableColumn['type'], first: DecisionTableCondition | null, second: DecisionTableCondition | null): boolean {
  if (!first || !second) return true
  if (type === 'boolean') return [false, true].some(value => matches(first, value) && matches(second, value))
  if (type === 'string') {
    if (first.operator === 'EQ') return matches(second, first.value)
    if (second.operator === 'EQ') return matches(first, second.value)
    return true
  }
  let lower: Bound | undefined, upper: Bound | undefined
  const excluded: number[] = []
  for (const condition of [first, second]) {
    const value = Number(condition.value)
    if (condition.operator === 'NE') excluded.push(value)
    else if (condition.operator === 'EQ') {
      lower = strongerLower(lower, { value, inclusive: true })
      upper = strongerUpper(upper, { value, inclusive: true })
    } else if (condition.operator === 'GT' || condition.operator === 'GE') {
      lower = strongerLower(lower, { value, inclusive: condition.operator === 'GE' })
    } else {
      upper = strongerUpper(upper, { value, inclusive: condition.operator === 'LE' })
    }
  }
  if (!lower || !upper) return true
  if (lower.value < upper.value) return true
  if (lower.value > upper.value || !lower.inclusive || !upper.inclusive) return false
  return !excluded.some(value => value === lower!.value)
}

interface Bound { value: number; inclusive: boolean }
function strongerLower(previous: Bound | undefined, next: Bound): Bound {
  if (!previous || previous.value < next.value || previous.value === next.value && previous.inclusive && !next.inclusive) return next
  return previous
}
function strongerUpper(previous: Bound | undefined, next: Bound): Bound {
  if (!previous || previous.value > next.value || previous.value === next.value && previous.inclusive && !next.inclusive) return next
  return previous
}
function matches(condition: DecisionTableCondition, candidate: unknown): boolean {
  if (condition.operator === 'EQ') return candidate === condition.value
  if (condition.operator === 'NE') return candidate !== condition.value
  if (typeof candidate !== 'number' || typeof condition.value !== 'number') return false
  if (condition.operator === 'GT') return candidate > condition.value
  if (condition.operator === 'GE') return candidate >= condition.value
  if (condition.operator === 'LT') return candidate < condition.value
  return candidate <= condition.value
}
function matchesType(value: unknown, type: DecisionTableColumn['type']): boolean {
  switch (type) {
    case 'string': return typeof value === 'string'
    case 'integer': return typeof value === 'number' && Number.isInteger(value)
    case 'number': return typeof value === 'number' && Number.isFinite(value)
    case 'boolean': return typeof value === 'boolean'
  }
}
function schema(columns: DecisionTableColumn[]) {
  const properties = Object.fromEntries(columns.map(field => [field.key, {
    type: field.type, title: field.label, ...(field.sensitive ? { 'x-sensitive': true } : {})
  }]))
  return columns.length
    ? { type: 'object' as const, properties, required: columns.map(field => field.key), additionalProperties: false as const }
    : emptyObjectSchema()
}
function validKey(key: string): boolean {
  return /^[A-Za-z][A-Za-z0-9_]{0,63}$/.test(key) && !['__proto__', 'prototype', 'constructor'].includes(key)
}
function newRuleId(index: number): string {
  return `rule_${index + 1}_${crypto.randomUUID().replaceAll('-', '').slice(0, 12)}`
}

function defaultValue(type: DecisionTableColumn['type']): string | number | boolean {
  return type === 'boolean' ? false : type === 'integer' || type === 'number' ? 0 : ''
}
