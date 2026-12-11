/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { z } from 'zod'
import type { BusinessFlowDocument } from '@/types/engine/business-flow'
import { allNodes } from './flow-model'
import { requireFieldSchema } from '@/types/engine/field-schema-definition'
import { isObject } from '@/types/engine/field-schema'
const fieldSchema = z.unknown().superRefine((value, ctx) => {
  try { requireFieldSchema(value) } catch (error) { ctx.addIssue({ code: 'custom', message: error instanceof Error ? error.message : '字段契约无效' }) }
})
const binding = z.object({ kind: z.enum(['CONSTANT', 'INPUT', 'NODE', 'ITEM', 'INDEX', 'OBJECT']), value: z.unknown().optional(), nodeId: z.string().optional(), path: z.array(z.string()).optional(), hasDefault: z.boolean().optional(), defaultValue: z.unknown().optional(), steps: z.array(z.record(z.string(), z.unknown())).optional(), fields: z.record(z.string(), z.unknown()).optional() }).strict()
const node = z.object({ id: z.string().regex(/^[A-Za-z][A-Za-z0-9_]{0,63}$/), name: z.string(), kind: z.enum(['START', 'END', 'MAP', 'COMPONENT', 'DATA', 'IF', 'JUMP', 'COLLECTION', 'ATOMIC', 'SCRIPT', 'FOR', 'WHILE', 'ITERATOR', 'SWITCH', 'BREAK', 'HALT']), x: z.number().finite(), y: z.number().finite(), inputs: z.record(z.string(), binding), outputSchema: fieldSchema.optional(), inputSchema: fieldSchema.optional(), componentCode: z.string().optional(), componentVersion: z.number().int().positive().optional(), operationCode: z.string().optional(), operationVersion: z.number().int().positive().optional(), condition: z.record(z.string(), z.unknown()).optional(), collection: z.record(z.string(), z.unknown()).optional(), capability: z.string().optional(), config: z.record(z.string(), z.unknown()).optional(), script: z.object({ code: z.string(), version: z.string().regex(/^[1-9][0-9]*$/), language: z.string() }).strict().optional(), loop: z.object({ times: binding.optional(), source: binding.optional(), maxIterations: z.number().int().min(1).max(1000), body: z.unknown() }).strict().optional(), selector: binding.optional(), cases: z.array(z.string()).optional(), haltStatus: z.enum(['SUCCESS', 'FAILED']).optional() }).strict()
const document = z.object({ documentVersion: z.literal('2.0'), inputSchema: fieldSchema, outputSchema: fieldSchema, nodes: z.array(node).max(200), edges: z.array(z.object({ id: z.string(), source: z.string(), target: z.string(), port: z.string().optional() }).strict()).max(600), limits: z.record(z.string(), z.unknown()).optional() }).strict()
export function parseFlowDocument(text: string, component: boolean): BusinessFlowDocument {
  if (new TextEncoder().encode(text).length > 1_048_576) throw new Error('流程文档不能超过 1 MB')
  const data: unknown = JSON.parse(text)
  function check(raw: unknown, depth: number) {
    if (depth > 8) throw new Error('循环最多嵌套 8 层')
    const result = document.safeParse(raw)
    if (!result.success) throw new Error(result.error.issues.map(i => `${i.path.join('.')}: ${i.message}`).slice(0, 5).join('；'))
    const ids = new Set(result.data.nodes.map(n => n.id)), edges = new Set<string>()
    for (const edge of result.data.edges) { if (edges.has(edge.id) || !ids.has(edge.source) || !ids.has(edge.target)) throw new Error('连线标识重复或端点不存在'); edges.add(edge.id) }
    for (const n of result.data.nodes) {
      if (!component && !['START', 'END', 'MAP', 'DATA', 'COMPONENT', 'IF', 'JUMP'].includes(n.kind)) throw new Error('原子能力和循环需要在业务组件内部配置')
      Object.values(n.inputs).forEach(value => checkBinding(value))
      checkBinding(n.selector); checkBinding(n.collection?.source)
      checkCondition(n.condition)
      if (n.loop) { checkBinding(n.loop.times); checkBinding(n.loop.source); check(n.loop.body, depth + 1) }
    }
  }
  check(data, 0)
  const parsed = data as BusinessFlowDocument
  const nodes = allNodes(parsed)
  if (nodes.length > 200 || new Set(nodes.map(n => n.id)).size !== nodes.length) throw new Error('全图节点标识必须唯一，且最多 200 个节点')
  return parsed
}

function checkBinding(raw: unknown, depth = 0): void {
  if (raw === undefined) return
  if (!isObject(raw) || depth > 64) throw new Error('字段绑定结构无效或嵌套过深')
  const parsed = binding.safeParse(raw)
  if (!parsed.success) throw new Error('字段绑定结构无效')
  Object.values(parsed.data.fields || {}).forEach(value => checkBinding(value, depth + 1))
  for (const step of parsed.data.steps || []) {
    if (Object.hasOwn(step, 'schema')) requireFieldSchema(step.schema)
    checkBinding(step.operand, depth + 1)
  }
}
function checkCondition(raw: unknown, depth = 0): void {
  if (raw === undefined) return
  if (!isObject(raw) || depth > 64) throw new Error('条件结构无效或嵌套过深')
  checkBinding(raw.left); checkBinding(raw.right)
  if (raw.children !== undefined) {
    if (!Array.isArray(raw.children)) throw new Error('条件结构无效')
    raw.children.forEach(child => checkCondition(child, depth + 1))
  }
}
