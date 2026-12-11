/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { describe, expect, it } from 'vitest'
import { emptyFlow, insertNode, allNodes, nodePorts } from '@/views/engine/flow/flow-model'
import { parseFlowDocument } from '@/views/engine/flow/flow-protocol'

describe('JSON rule protocol', () => {
  it('round trips independent nodes and nested loop bodies without inventing edges', () => {
    const document = emptyFlow(), id = insertNode(document, 'ITERATOR', undefined, { x: 60, y: 80 })
    const loop = document.nodes.find(n => n.id === id)!
    insertNode(loop.loop!.body, 'ATOMIC')
    const roundTrip = parseFlowDocument(JSON.stringify(document), true)
    expect(roundTrip).toEqual(document); expect(roundTrip.edges).toEqual([]); expect(loop.loop!.body.edges).toEqual([])
    expect(allNodes(roundTrip)).toHaveLength(6)
  })
  it('rejects old protocols, unknown fields, cross-scope edges and duplicate nested ids', () => {
    const document = emptyFlow()
    expect(() => parseFlowDocument(JSON.stringify({ ...document, documentVersion: '1.0' }), true)).toThrow()
    expect(() => parseFlowDocument(JSON.stringify({ ...document, expression: 'THEN(a,b)' }), true)).toThrow()
    const loopId = insertNode(document, 'FOR')
    const loop = document.nodes.find(n => n.id === loopId)!
    loop.loop!.body.nodes[0]!.id = document.nodes[0]!.id
    expect(() => parseFlowDocument(JSON.stringify(document), true)).toThrow('唯一')
    loop.loop!.body.nodes[0]!.id = 'uniqueStart'
    document.edges.push({ id: 'cross', source: document.nodes[0]!.id, target: 'uniqueStart' })
    expect(() => parseFlowDocument(JSON.stringify(document), true)).toThrow('端点')
  })
  it('keeps component implementation capabilities out of external flow authoring', () => {
    const document = emptyFlow(); insertNode(document, 'ATOMIC')
    expect(() => parseFlowDocument(JSON.stringify(document), false)).toThrow('业务组件内部')
    expect(nodePorts({ ...document.nodes[0]!, kind: 'BREAK' })).toEqual([])
    expect(nodePorts({ ...document.nodes[0]!, kind: 'HALT' })).toEqual([])
  })
})

const invalidSchemas: unknown[] = [
  { type: 'array' }, { type: ['null'] }, { type: ['string', 'number'] },
  { type: 'object', properties: { rows: { type: 'array' } } },
  { type: 'object', properties: [] }, { type: 'object', required: ['absent'] },
  { type: 'object', properties: { constructor: { type: 'string' } } },
  { type: 'string', items: { type: 'string' } }, { type: 'string', minLength: -1 },
  { type: 'number', minimum: 2, maximum: 1 }, { type: 'number', minLength: 1 },
  { type: 'string', title: {} }, { type: 'string', format: 'uuid' },
  { type: 'string', enum: [] }, { type: 'string', default: 1 },
  { type: 'integer', enum: [1.2] }, { type: 'object', additionalProperties: true },
  { type: 'string', unknown: true }
]
describe('flow schema import boundary', () => {
  it.each(invalidSchemas)('rejects malformed schema before replacing the editor document: %j', schema => {
    expect(() => parseFlowDocument(JSON.stringify({ ...emptyFlow(), inputSchema: schema }), true)).toThrow()
  })
  it('checks schema depth and size', () => {
    let schema: unknown = { type: 'string' }
    for (let i = 0; i < 18; i++) schema = { type: 'array', items: schema }
    expect(() => parseFlowDocument(JSON.stringify({ ...emptyFlow(), inputSchema: schema }), true)).toThrow()
    schema = { type: 'object', properties: Object.fromEntries(Array.from({ length: 512 }, (_, i) => [`f${i}`, { type: 'string' }])) }
    expect(() => parseFlowDocument(JSON.stringify({ ...emptyFlow(), inputSchema: schema }), true)).toThrow()
  })
  it('checks node, loop and transform contracts including operand bindings', () => {
    const flow = emptyFlow(), id = insertNode(flow, 'FOR')
    const node = flow.nodes.find(item => item.id === id)!
    for (const location of ['node', 'loop', 'operand', 'condition', 'collection', 'selector'] as const) {
      const document = structuredClone(flow), target = document.nodes.find(item => item.id === id)!
      const invalid = { kind: 'INPUT', steps: [{ function: 'JSON_GET', version: 1, schema: { type: 'array' } }] }
      if (location === 'node') Object.assign(target, { outputSchema: { type: 'array' } })
      if (location === 'loop') Object.assign(target.loop!.body, { outputSchema: { type: 'array' } })
      if (location === 'operand') Object.assign(target.inputs, { a: { kind: 'OBJECT', fields: { b: { kind: 'INPUT', steps: [{ function: 'ADD', version: 1, operand: invalid }] } } } })
      if (location === 'condition') Object.assign(target, { condition: { logic: 'NOT', children: [{ logic: 'RULE', left: invalid }] } })
      if (location === 'collection') Object.assign(target, { collection: { source: invalid, maxItems: 1, failurePolicy: 'FAIL' } })
      if (location === 'selector') Object.assign(target, { selector: invalid })
      expect(() => parseFlowDocument(JSON.stringify(document), true), location).toThrow()
    }
    expect(node.loop).toBeDefined()
  })
  it('accepts valid nullable contracts and treats literal schema-shaped data as ordinary data', () => {
    const document = emptyFlow()
    document.inputSchema = { type: 'object', properties: { rows: { type: ['array', 'null'], items: { type: 'string', enum: ['ok'], default: 'ok' }, default: null } } }
    document.nodes[0]!.inputs = { data: { kind: 'CONSTANT', value: { schema: { type: 'array' } } } }
    expect(parseFlowDocument(JSON.stringify(document), true)).toEqual(document)
  })
})
