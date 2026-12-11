/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { describe, expect, it } from 'vitest'
import {
  compileDecisionTable,
  createDecisionTableRule,
  emptyDecisionTable,
  findDecisionTableOverlaps,
  MAX_DECISION_TABLE_RULES,
  readDecisionTable,
  validateDecisionTable,
  type DecisionTableDefinition
} from '@/views/engine/flow/decision-table'
import { parseFlowDocument } from '@/views/engine/flow/flow-protocol'
import { emptyFlow } from '@/views/engine/flow/flow-model'

function adultPricingTable(): DecisionTableDefinition {
  return {
    ...emptyDecisionTable(),
    inputColumns: [{ key: 'age', label: '年龄', type: 'integer', sensitive: false }],
    outputColumns: [{ key: 'eligible', label: '符合条件', type: 'boolean', sensitive: false }],
    defaultOutputs: { eligible: false },
    rules: [
      { ruleId: 'adult', conditions: { age: { operator: 'GE', value: 18 } }, outputs: { eligible: true }, reason: '年满 18 周岁', resultCode: 'ELIGIBLE' },
      { ruleId: 'minor', conditions: { age: { operator: 'LT', value: 18 } }, outputs: { eligible: false }, reason: '未满 18 周岁', resultCode: 'INELIGIBLE' }
    ]
  }
}

describe('decision table', () => {
  it('compiles an independent, versionable atomic asset with a public field contract', () => {
    const table = adultPricingTable()
    const document = parseFlowDocument(JSON.stringify(compileDecisionTable(emptyFlow(), table)), true)
    const decision = document.nodes.find(node => node.capability === 'decisionTable')

    expect(document.inputSchema).toMatchObject({ properties: { age: { type: 'integer' } }, required: ['age'] })
    expect(document.outputSchema).toMatchObject({ properties: { result: { type: 'object', properties: { eligible: { type: 'boolean' } } } } })
    expect(decision?.config?.decisionTable).toMatchObject({ hitPolicy: 'FIRST_MATCH' })
    expect((decision?.config?.decisionTable as DecisionTableDefinition).rules[0]).toMatchObject({ ruleId: 'adult', resultCode: 'ELIGIBLE' })
    expect(readDecisionTable(document)?.rules.map(rule => rule.ruleId)).toEqual(['adult', 'minor'])
  })

  it('creates stable rule IDs and retains them when rule order changes', () => {
    const table = adultPricingTable()
    const added = createDecisionTableRule(table)
    table.rules.push(added)
    const saved = readDecisionTable(compileDecisionTable(emptyFlow(), table))

    expect(added.ruleId).toMatch(/^rule_3_[a-f0-9]{12}$/)
    expect(saved?.rules.map(rule => rule.ruleId)).toEqual(['adult', 'minor', added.ruleId])
  })

  it('identifies overlapping conditions and blocks them under unique-hit policy', () => {
    const table = adultPricingTable()
    table.rules[1]!.conditions.age = { operator: 'LE', value: 18 }

    expect(findDecisionTableOverlaps(table)).toEqual([
      { firstRuleId: 'adult', secondRuleId: 'minor', firstIndex: 0, secondIndex: 1 }
    ])
    expect(validateDecisionTable(table)).toBeNull()
    table.hitPolicy = 'UNIQUE'
    expect(validateDecisionTable(table)).toContain('不允许规则条件重叠')
  })

  it('collects all matches into an array contract', () => {
    const table = adultPricingTable()
    table.hitPolicy = 'ALL_COLLECT'
    const document = parseFlowDocument(JSON.stringify(compileDecisionTable(emptyFlow(), table)), true)

    expect(document.outputSchema).toMatchObject({ properties: { result: { type: 'array', items: { properties: { eligible: { type: 'boolean' } } } } } })
  })

  it('keeps the maximum rule count inside the flow protocol node limit', () => {
    const table = adultPricingTable()
    table.rules = Array.from({ length: MAX_DECISION_TABLE_RULES }, (_, index) => ({
      ruleId: `rule_${index + 1}`,
      conditions: { age: { operator: 'GE', value: index } },
      outputs: { eligible: index % 2 === 0 }, reason: '', resultCode: ''
    }))

    const document = parseFlowDocument(JSON.stringify(compileDecisionTable(emptyFlow(), table)), true)
    expect(document.nodes).toHaveLength(3)
    expect(document.nodes.length).toBeLessThanOrEqual(200)
  })

  it('rejects excessive rules, mismatched cell types, and invalid defaults', () => {
    const table = adultPricingTable()
    table.rules = Array.from({ length: MAX_DECISION_TABLE_RULES + 1 }, (_, index) => ({
      ruleId: `rule_${index + 1}`, conditions: { age: { operator: 'EQ', value: 18 } },
      outputs: { eligible: true }, reason: '', resultCode: ''
    }))
    expect(validateDecisionTable(table)).toContain(`最多支持 ${MAX_DECISION_TABLE_RULES} 条规则`)

    table.rules = adultPricingTable().rules
    table.rules[0]!.conditions.age = { operator: 'GE', value: '18' }
    expect(validateDecisionTable(table)).toContain('比较符或比较值')

    table.rules[0]!.conditions.age = { operator: 'EQ', value: 18 }
    table.inputColumns[0]!.type = 'string'
    expect(validateDecisionTable(table)).toContain('比较符或比较值')

    table.inputColumns[0]!.type = 'integer'
    delete table.defaultOutputs.eligible
    expect(validateDecisionTable(table)).toContain('默认结果')
    table.defaultOutputs.eligible = 'false'
    expect(validateDecisionTable(table)).toContain('默认结果')
  })
})
