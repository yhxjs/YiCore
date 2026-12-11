/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { emptyObjectSchema, fieldType, type FieldSchema } from '@/types/engine/field-schema'
import type { BusinessFlowDocument, BusinessFlowNode, BusinessFlowEdge, FlowBinding, FlowNodeKind } from '@/types/engine/business-flow'
import type { BusinessComponent } from '@/api/engine/business-component'
import type { OperationContract } from '@/api/engine/data-access'
export const nodeLabels: Record<FlowNodeKind, string> = { START: '流程输入', END: '流程输出', MAP: '字段映射', COMPONENT: '业务组件', DATA: '获取数据', IF: '条件控制', JUMP: '跳转节点', COLLECTION: '列表处理', ATOMIC: '原子能力', SCRIPT: '脚本', FOR: '次数循环', WHILE: '条件循环', ITERATOR: '迭代循环', SWITCH: '多路分支', BREAK: '跳出循环', HALT: '显式终止' }
export const nodeIdPrefixes: Record<FlowNodeKind, string> = { START: 'S', END: 'E', MAP: 'M', COMPONENT: 'C', DATA: 'D', IF: 'I', JUMP: 'J', COLLECTION: 'L', ATOMIC: 'A', SCRIPT: 'P', FOR: 'F', WHILE: 'W', ITERATOR: 'T', SWITCH: 'X', BREAK: 'B', HALT: 'H' }
export const stepKinds: FlowNodeKind[] = ['DATA', 'COMPONENT', 'MAP']
export const controlKinds: FlowNodeKind[] = ['JUMP', 'IF']
export const loopKinds: FlowNodeKind[] = ['FOR', 'WHILE', 'ITERATOR']
export type NodeTemplate = Partial<BusinessFlowNode> & { kind: FlowNodeKind }
export const nodeDragType = 'application/x-yicore-flow-node'
export interface NodePosition { x: number; y: number }
export const newId = () => `n_${crypto.randomUUID().replace(/-/g, '').slice(0, 16)}`
export function newNodeId(kind: FlowNodeKind, usedIds: Set<string>): string {
  let id: string
  do { id = `${nodeIdPrefixes[kind]}_${Array.from(crypto.getRandomValues(new Uint8Array(6)), value => (value % 36).toString(36)).join('')}` } while (usedIds.has(id))
  usedIds.add(id); return id
}
export const clone = <T>(value: T): T => JSON.parse(JSON.stringify(value)) as T
export function newNode(kind: FlowNodeKind, x = 280, y = 240, usedIds = new Set<string>()): BusinessFlowNode {
  return { id: newNodeId(kind, usedIds), name: nodeLabels[kind], kind, x, y, inputs: {}, ...(kind === 'MAP' || kind === 'COLLECTION' ? { outputSchema: emptyObjectSchema() } : {}), ...(kind === 'COLLECTION' ? { collection: { maxItems: 100, failurePolicy: 'FAIL' as const, distinctPaths: [] } } : {}), ...(loopKinds.includes(kind) ? { loop: { maxIterations: 100, times: { kind: 'CONSTANT' as const, value: 1 }, body: emptyFlow(usedIds) } } : {}), ...(kind === 'SWITCH' ? { cases: ['case1'] } : {}), ...(kind === 'IF' || kind === 'WHILE' ? { condition: { logic: 'RULE' as const, operator: 'EQ' } } : {}) }
}
export function edge(source: string, target: string, port = 'NEXT'): BusinessFlowEdge { return { id: newId(), source, target, port } }
export function emptyFlow(usedIds = new Set<string>()): BusinessFlowDocument {
  const start = newNode('START', 280, 90, usedIds), end = newNode('END', 280, 260, usedIds)
  return { documentVersion: '2.0', inputSchema: emptyObjectSchema(), outputSchema: emptyObjectSchema(), nodes: [start, end], edges: [] }
}
/** Creation never changes edges. Authors explicitly connect the ports. */
export function insertNode(document: BusinessFlowDocument, kind: FlowNodeKind, selected?: string, position?: NodePosition, root = document): string {
  const anchor = document.nodes.find(n => n.id === selected)
  const node = newNode(kind, position?.x ?? (anchor?.x ?? 280) + 60, position?.y ?? (anchor?.y ?? 120) + 130, new Set(allNodes(root).map(n => n.id)))
  document.nodes.push(node)
  return node.id
}
export function nodePorts(node: BusinessFlowNode): string[] {
  return ['END', 'BREAK', 'HALT'].includes(node.kind) ? [] : node.kind === 'IF' ? ['TRUE', 'FALSE'] : node.kind === 'SWITCH' ? [...node.cases ?? [], 'DEFAULT'] : ['NEXT']
}
export function allNodes(document: BusinessFlowDocument): BusinessFlowNode[] {
  return document.nodes.flatMap(node => [node, ...node.loop ? allNodes(node.loop.body) : []])
}
/** All destinations except the step itself and its ancestors: moving a node on the canvas never changes this rule. */
export function targetNodes(document: BusinessFlowDocument, source: string): BusinessFlowNode[] {
  const ancestors = new Set<string>(), pending = [source]
  while (pending.length) {
    const id = pending.pop()!; if (ancestors.has(id)) continue; ancestors.add(id)
    document.edges.filter(e => e.target === id).forEach(e => pending.push(e.source))
  }
  return document.nodes.filter(n => n.kind !== 'START' && !ancestors.has(n.id))
}
export function setTarget(document: BusinessFlowDocument, source: string, port: string, target?: string): boolean {
  const node = document.nodes.find(n => n.id === source)
  if (!node || node.kind === 'END' || !nodePorts(node).includes(port)) return false
  if (target && !targetNodes(document, source).some(n => n.id === target)) return false
  const previous = document.edges.find(e => e.source === source && (e.port || 'NEXT') === port)
  document.edges = document.edges.filter(e => e.source !== source || (e.port || 'NEXT') !== port)
  if (target) document.edges.push(previous ? { ...previous, target } : edge(source, target, port))
  return true
}
/** A field is available only when every incoming path has executed its producer. */
export function availableNodes(document: BusinessFlowDocument, target: string): Set<string> {
  const before = new Map<string, Set<string>>(), after = new Map<string, Set<string>>()
  const pending = new Set(document.nodes.map(n => n.id))
  for (let pass = 0; pass < document.nodes.length && pending.size; pass++) {
    for (const node of document.nodes) {
      if (!pending.has(node.id)) continue
      const inputs = document.edges.filter(e => e.target === node.id)
      if (node.kind === 'START' ? inputs.length > 0 : !inputs.length || inputs.some(e => !after.has(e.source))) continue
      const sources = inputs.map(e => after.get(e.source)!)
      const available = new Set(sources[0] ?? [])
      sources.slice(1).forEach(source => { for (const id of available) if (!source.has(id)) available.delete(id) })
      before.set(node.id, available)
      const produced = new Set(available)
      if (stepKinds.includes(node.kind) || ['COLLECTION', 'ATOMIC', 'SCRIPT', ...loopKinds].includes(node.kind)) produced.add(node.id)
      after.set(node.id, produced); pending.delete(node.id)
    }
  }
  return before.get(target) ?? new Set()
}
export interface SourceField { key: string; label: string; schema: FieldSchema; binding: FlowBinding }
export function exposeComponentInput(document: BusinessFlowDocument, node: BusinessFlowNode, schema: FieldSchema, key: string): void {
  const field = schema.properties?.[key]
  if (!field || ['__proto__', 'prototype', 'constructor'].includes(key)) throw new Error('此字段不能作为组件输入。')
  const existing = document.inputSchema.properties?.[key]
  if (existing && JSON.stringify(existing) !== JSON.stringify(field)) throw new Error(`组件输入已有不同定义的 ${key}，请通过“引用字段”选择已有输入。`)
  document.inputSchema = { ...document.inputSchema, properties: { ...document.inputSchema.properties, [key]: clone(field) },
    required: [...new Set([...(document.inputSchema.required ?? []), ...(schema.required?.includes(key) ? [key] : [])])] }
  node.inputs = { ...node.inputs, [key]: { kind: 'INPUT', path: [key] } }
}
export function addOutputField(document: BusinessFlowDocument, node: BusinessFlowNode, source: SourceField): void {
  const key = source.binding.path?.at(-1)
  if (node.kind !== 'END' || !key || ['__proto__', 'prototype', 'constructor'].includes(key)) throw new Error('请选择可输出的字段。')
  if (Object.hasOwn(document.outputSchema.properties ?? {}, key)) throw new Error(`输出字段 ${key} 已存在，请直接修改它的来源。`)
  document.outputSchema = { ...document.outputSchema, properties: { ...document.outputSchema.properties, [key]: clone(source.schema) } }
  node.inputs = { ...node.inputs, [key]: clone(source.binding) }
}
export function fieldSources(document: BusinessFlowDocument, nodeId: string, components: BusinessComponent[], operations: OperationContract[] = [], component = false): SourceField[] {
  const result: SourceField[] = []
  function fields(schema: FieldSchema, label: string, binding: FlowBinding, depth = 0) {
    if (depth > 16) return
    result.push({ key: `${binding.kind}:${binding.nodeId ?? ''}:${JSON.stringify(binding.path ?? [])}`, label, schema, binding })
    if (fieldType(schema) === 'object') Object.entries(schema.properties ?? {}).forEach(([name, child]) => fields(child, `${label} / ${child.title || name}`, { ...binding, path: [...binding.path ?? [], name] }, depth + 1))
  }
  fields(document.inputSchema, component ? '组件输入' : '流程输入', { kind: 'INPUT', path: [] })
  const available = availableNodes(document, nodeId)
  document.nodes.filter(n => available.has(n.id)).forEach(node => {
    const schema = node.kind === 'COLLECTION' || loopKinds.includes(node.kind) ? listOutputSchema(node) : ['MAP', 'ATOMIC', 'SCRIPT'].includes(node.kind) ? node.outputSchema : node.kind === 'DATA'
      ? operations.find(o => o.code === node.operationCode && o.version === node.operationVersion)?.outputSchema
      : components.find(c => c.code === node.componentCode && c.version === node.componentVersion)?.outputSchema
    if (schema) fields(schema, node.name, { kind: 'NODE', nodeId: node.id, path: [] })
  })
  const active = document.nodes.find(n => n.id === nodeId)
  if (active?.kind === 'COLLECTION' && active.collection?.source) {
    const source = active.collection.source
    const schema = result.find(f => f.binding.kind === source.kind && f.binding.nodeId === source.nodeId && JSON.stringify(f.binding.path) === JSON.stringify(source.path ?? []))?.schema
    if (schema?.items) fields(schema.items, '当前记录', { kind: 'ITEM', path: [] })
  }
  return result
}

export function listOutputSchema(node: BusinessFlowNode): FieldSchema {
  const properties: Record<string, FieldSchema> = { items: { type: 'array', items: node.loop?.body.outputSchema ?? node.outputSchema ?? emptyObjectSchema(), maxItems: node.loop?.maxIterations ?? node.collection?.maxItems ?? 100 } }
  if (node.kind === 'COLLECTION') {
    properties.errors = { type: 'array', items: { type: 'object', properties: { index: { type: 'integer', title: '记录下标（从 0 开始）' }, code: { type: 'string', title: '错误代码' } }, required: ['index', 'code'] }, maxItems: node.collection?.maxItems ?? 100 }
    properties.skipped = { type: 'integer', title: '未输出的记录数' }
  }
  return { type: 'object', properties, required: Object.keys(properties) }
}
