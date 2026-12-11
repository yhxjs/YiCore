/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { describe, expect, it, vi } from 'vitest'
import { availableNodes, emptyFlow, insertNode, fieldSources, setTarget, targetNodes, edge, exposeComponentInput, addOutputField, allNodes, nodeIdPrefixes, newNodeId } from '@/views/engine/flow/flow-model'
import type { OperationContract } from '@/api/engine/data-access'
import { acceptsTransform, transformedSchema } from '@/views/engine/flow/flow-transforms'

describe('business flow field visibility', () => {
  it('uses a distinct fixed letter per node kind and six random characters without collisions', () => {
    expect(new Set(Object.values(nodeIdPrefixes)).size).toBe(Object.keys(nodeIdPrefixes).length)
    const used = new Set(['M_000000'])
    const random = vi.spyOn(crypto, 'getRandomValues').mockReturnValueOnce(new Uint8Array(6)).mockReturnValueOnce(new Uint8Array(6).fill(1))
    try { expect(newNodeId('MAP', used)).toBe('M_111111'); expect(used.size).toBe(2) } finally { random.mockRestore() }
    const document = emptyFlow()
    for (const kind of Object.keys(nodeIdPrefixes) as (keyof typeof nodeIdPrefixes)[]) {
      insertNode(document, kind)
    }
    for (const node of allNodes(document)) expect(node.id).toMatch(new RegExp(`^${nodeIdPrefixes[node.kind]}_[a-z0-9]{6}$`))
    expect(new Set(allNodes(document).map(n => n.id)).size).toBe(allNodes(document).length)
  })
  it('checks outer and nested canvas ids when inserting into a loop', () => {
    const document = emptyFlow(), map = insertNode(document, 'MAP'), loop = insertNode(document, 'FOR')
    document.nodes.find(n => n.id === map)!.id = 'M_000000'
    const body = document.nodes.find(n => n.id === loop)!.loop!.body
    const random = vi.spyOn(crypto, 'getRandomValues').mockReturnValueOnce(new Uint8Array(6)).mockReturnValueOnce(new Uint8Array(6).fill(2))
    try { expect(insertNode(body, 'MAP', undefined, undefined, document)).toBe('M_222222') } finally { random.mockRestore() }
    expect(new Set(allNodes(document).map(n => n.id)).size).toBe(allNodes(document).length)
  })
  it('offers arithmetic after JSON extraction and preserves its declared result structure', () => {
    const schema = transformedSchema({ type: 'string' }, [{ function: 'JSON_GET', version: 1, path: '/items/0/price', schema: { type: 'number' } }])
    expect(acceptsTransform({ type: 'string' }, 'MULTIPLY')).toBe(false)
    expect(acceptsTransform(schema, 'MULTIPLY')).toBe(true)
    expect(acceptsTransform({ type: 'array', items: { type: 'number' } }, 'JSON_GET')).toBe(true)
    expect(transformedSchema({ type: 'string' }, [{ function: 'JSON_GET', version: 1, path: '/data', schema: { type: 'object', properties: { name: { type: 'string' } }, required: ['name'] } }])).toEqual({ type: 'object', properties: { name: { type: 'string' } }, required: ['name'] })
    expect(transformedSchema({ type: 'object', properties: { private: { type: 'number', 'x-sensitive': true } } }, [{ function: 'JSON_GET', version: 1, path: '/private', schema: { type: 'number' } }])['x-sensitive']).toBe(true)
  })
  it('exposes a parameter once with its contract and binding without connecting nodes', () => {
    const doc = emptyFlow(), id = insertNode(doc, 'ATOMIC'), node = doc.nodes.find(n => n.id === id)!
    const schema = { type: 'object' as const, properties: { phone: { type: 'string' as const, title: '手机号', 'x-sensitive': true } }, required: ['phone'] }
    exposeComponentInput(doc, node, schema, 'phone')
    exposeComponentInput(doc, node, schema, 'phone')
    expect(doc.inputSchema.properties?.phone).toEqual(schema.properties.phone)
    expect(doc.inputSchema.properties?.phone).not.toBe(schema.properties.phone)
    expect(doc.inputSchema.required).toEqual(['phone'])
    expect(node.inputs?.phone).toEqual({ kind: 'INPUT', path: ['phone'] })
    expect(doc.edges).toEqual([])
    const before = JSON.stringify(doc)
    expect(() => exposeComponentInput(doc, node, { type: 'object', properties: { phone: { type: 'number' } } }, 'phone')).toThrow('已有不同定义')
    expect(JSON.stringify(doc)).toBe(before)
  })
  it('creates an output with its selected source and refuses to replace an existing output', () => {
    const doc = emptyFlow(), end = doc.nodes.find(n => n.kind === 'END')!
    doc.inputSchema = { type: 'object', properties: { phone: { type: 'string', title: '手机号', 'x-sensitive': true } } }
    const source = fieldSources(doc, end.id, [], [], true).find(s => s.binding.path?.[0] === 'phone')!
    addOutputField(doc, end, source)
    expect(doc.outputSchema.properties?.phone).toEqual(doc.inputSchema.properties?.phone)
    expect(end.inputs?.phone).toEqual({ kind: 'INPUT', path: ['phone'] })
    const before = JSON.stringify(doc)
    expect(() => addOutputField(doc, end, source)).toThrow('已存在')
    expect(JSON.stringify(doc)).toBe(before)
    expect(doc.edges).toEqual([])
  })
  it('creates a disconnected condition and leaves all connections to the author', () => {
    const doc = emptyFlow(), id = insertNode(doc, 'IF')
    expect(doc.nodes).toHaveLength(3)
    expect(doc.edges).toEqual([])
    expect(doc.nodes.find(n => n.id === id)?.kind).toBe('IF')
  })
  it('excludes skipped branch results after paths meet and preserves common upstream fields', () => {
    const doc = emptyFlow(), upstream = insertNode(doc, 'MAP'), choice = insertNode(doc, 'IF', upstream)
    const yes = insertNode(doc, 'MAP', choice), afterYes = insertNode(doc, 'MAP', yes)
    const end = doc.nodes.find(n => n.kind === 'END')!.id
    doc.edges = [edge(doc.nodes[0]!.id, upstream), edge(upstream, choice), edge(choice, yes, 'TRUE'), edge(choice, end, 'FALSE'), edge(yes, afterYes), edge(afterYes, end)]
    expect(availableNodes(doc, afterYes)).toEqual(new Set([upstream, yes]))
    expect(availableNodes(doc, end)).toEqual(new Set([upstream]))
    expect(setTarget(doc, choice, 'FALSE', afterYes)).toBe(true)
    expect(availableNodes(doc, afterYes)).toEqual(new Set([upstream]))
    expect(availableNodes(doc, end)).toEqual(new Set([upstream, afterYes]))
  })
  it('uses one target per output port and rejects self, ancestor and missing targets without mutation', () => {
    const doc = emptyFlow(), choice = insertNode(doc, 'IF'), jump = insertNode(doc, 'JUMP', choice)
    const step = insertNode(doc, 'MAP', jump), end = doc.nodes.find(n => n.kind === 'END')!.id
    doc.edges = [edge(doc.nodes[0]!.id, choice), edge(choice, jump, 'TRUE'), edge(choice, end, 'FALSE'), edge(jump, step), edge(step, end)]
    expect(setTarget(doc, jump, 'NEXT', end)).toBe(true)
    expect(doc.edges.filter(e => e.source === jump)).toHaveLength(1)
    const snapshot = JSON.stringify(doc)
    for (const target of [jump, choice, 'missing']) expect(setTarget(doc, jump, 'NEXT', target)).toBe(false)
    expect(setTarget(doc, jump, 'TRUE', step)).toBe(false)
    expect(JSON.stringify(doc)).toBe(snapshot)
    expect(targetNodes(doc, jump).map(n => n.id)).not.toContain(choice)
  })
  it('keeps dropped positions and permits reconnection of an unconfigured path', () => {
    const doc = emptyFlow(), start = doc.nodes.find(n => n.kind === 'START')!
    const id = insertNode(doc, 'JUMP', start.id, { x: 123, y: 456 })
    expect(doc.nodes.find(n => n.id === id)).toMatchObject({ x: 123, y: 456 })
    expect(setTarget(doc, id, 'NEXT', undefined)).toBe(true)
    expect(doc.edges.some(e => e.source === id)).toBe(false)
    expect(setTarget(doc, id, 'NEXT', doc.nodes.find(n => n.kind === 'END')!.id)).toBe(true)
  })
  it('takes data fields from the selected immutable version rather than the newest catalog version', () => {
    const doc = emptyFlow(), id = insertNode(doc, 'DATA'), node = doc.nodes.find(n => n.id === id)!
    node.operationCode = 'customers'; node.operationVersion = 1
    const base = { id: '1', code: 'customers', name: '客户', description: '', type: 'STATIC' as const, definitionHash: 'hash', inputSchema: { type: 'object' as const }, permissions: [] }
    const operations: OperationContract[] = [{ ...base, version: 1, outputSchema: { type: 'object', properties: { old: { type: 'string' } } } }, { ...base, version: 2, outputSchema: { type: 'object', properties: { current: { type: 'string' } } } }]
    doc.edges = [edge(doc.nodes[0]!.id, id), edge(id, doc.nodes[1]!.id)]
    const fields = fieldSources(doc, doc.nodes.find(n => n.kind === 'END')!.id, [], operations)
    expect(fields.some(f => f.binding.path?.[0] === 'old')).toBe(true)
    expect(fields.some(f => f.binding.path?.[0] === 'current')).toBe(false)
  })
  it('offers upstream fields and preserves fixed bindings when display names change', () => {
    const doc = emptyFlow(), id = insertNode(doc, 'MAP')
    const node = doc.nodes.find(n => n.id === id)!
    node.outputSchema = { type: 'object', properties: { name: { type: 'string' } } }
    const end = doc.nodes.find(n => n.kind === 'END')!
    doc.edges = [edge(doc.nodes[0]!.id, id), edge(id, end.id)]
    expect(availableNodes(doc, end.id)).toEqual(new Set([id]))
    const field = fieldSources(doc, end.id, []).find(f => f.binding.path?.[0] === 'name')!
    node.name = '重命名'
    expect(fieldSources(doc, end.id, []).find(f => f.key === field.key)?.binding).toEqual(field.binding)
    expect(availableNodes(doc, id)).not.toContain(id)
  })
  it('never invents output from a cycle', () => {
    const doc = emptyFlow(), id = insertNode(doc, 'MAP')
    doc.edges = doc.edges.filter(e => e.target !== id)
    doc.edges.push({ id: 'cycle', source: id, target: id, port: 'NEXT' })
    expect(availableNodes(doc, doc.nodes.find(n => n.kind === 'END')!.id)).toEqual(new Set())
  })
})
