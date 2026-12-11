/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { fetchTraceDetail, type TraceGraph, type TraceGraphDocument, type TraceGraphNode, type YcExecStepVO, type YcTraceDetailVO } from '@/api/engine/trace'
import type { BusinessFlowDocument } from '@/types/engine/business-flow'

export type NodeState = 'SUCCEEDED' | 'FAILED' | 'RUNNING' | 'SKIPPED' | 'UNKNOWN'
export const stateLabels: Record<NodeState, string> = {
  SUCCEEDED: '成功', FAILED: '失败', RUNNING: '执行中', SKIPPED: '未执行', UNKNOWN: '无完整记录'
}
interface CallFrame { callId: string; callNodeId: string }
export interface VisualEvent { event: YcExecStepVO; calls: CallFrame[]; details: Record<string, unknown> }
export interface TraceScope {
  key: string
  name: string
  nodeId?: string
  variant: string
  graph: TraceGraph
  document: TraceGraphDocument
  calls: string[]
  after: number
  before: number
}
export interface VisualTrace { detail: YcTraceDetailVO; steps: YcExecStepVO[]; graphs: TraceGraph[] }

/** A graph must never infer skipped nodes from just the first event page. */
export async function loadVisualTrace(
  first: YcTraceDetailVO, signal: AbortSignal,
  progress: (count: number) => void = () => {}, fetchPage = fetchTraceDetail
): Promise<VisualTrace> {
  const steps = new Map(first.steps.map(step => [step.stepOrder, step]))
  const graphs = new Map(first.graphs.map(graph => [graph.chainCode + '@' + graph.chainVersion, graph]))
  let page = first
  while (page.hasMore) {
    signal.throwIfAborted()
    const cursor = page.steps.at(-1)?.stepOrder
    if (cursor == null) throw new Error('事件分页没有继续，请重新加载')
    page = await fetchPage(first.traceId, signal, cursor)
    signal.throwIfAborted()
    if (page.traceId !== first.traceId || page.id !== first.id || page.compiledHash !== first.compiledHash
        || page.chainCode !== first.chainCode || page.chainVersion !== first.chainVersion) {
      throw new Error('执行记录已变化，请重新加载')
    }
    if (page.hasMore && (page.steps.at(-1)?.stepOrder ?? 0) <= cursor) throw new Error('事件分页没有继续，请重新加载')
    page.steps.forEach(step => steps.set(step.stepOrder, step))
    page.graphs.forEach(graph => graphs.set(graph.chainCode + '@' + graph.chainVersion, graph))
    progress(steps.size)
  }
  signal.throwIfAborted()
  if (steps.size < page.stepTotal) throw new Error('事件尚未加载完整，请重新加载')
  return { detail: page, steps: [...steps.values()].sort((a, b) => a.stepOrder - b.stepOrder), graphs: [...graphs.values()] }
}

export function visualEvents(steps: YcExecStepVO[]): VisualEvent[] {
  return steps.map(event => {
    let details: Record<string, unknown> = {}
    try {
      const parsed: unknown = JSON.parse(event.detailJson)
      if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) details = parsed as Record<string, unknown>
    } catch { /* The event remains visible even when its extra details cannot be decoded. */ }
    const calls = Array.isArray(details.callPath) ? details.callPath.filter((frame): frame is CallFrame =>
      !!frame && typeof frame === 'object' && typeof frame.callId === 'string' && typeof frame.callNodeId === 'string') : []
    return { event, details, calls }
  })
}

const sameCalls = (calls: CallFrame[], ids: string[]) => calls.length === ids.length && calls.every((call, i) => call.callId === ids[i])
const inRange = (step: YcExecStepVO, scope: TraceScope) => step.stepOrder > scope.after && step.stepOrder < scope.before

export function scopeEvents(scope: TraceScope, events: VisualEvent[]) {
  return events.filter(({ event, calls }) => inRange(event, scope) && sameCalls(calls, scope.calls)
    && event.chainCode === scope.graph.chainCode && event.chainVersion === scope.graph.chainVersion)
}

export function rootScope(trace: VisualTrace): TraceScope | undefined {
  const graph = trace.graphs.find(item => item.chainCode === trace.detail.chainCode && item.chainVersion === trace.detail.chainVersion)
  return graph && { key: 'root', name: '流程画布', variant: `v${graph.chainVersion}`, graph, document: graph.document, calls: [], after: 0, before: Infinity }
}

export function childScopes(scope: TraceScope, node: TraceGraphNode, events: VisualEvent[], graphs: TraceGraph[]): TraceScope[] {
  if (node.body) {
    const iterations = scopeEvents(scope, events).filter(({ event }) => event.nodeId === node.id && event.eventType.startsWith('LOOP_ITERATION_'))
    return iterations.filter(({ event }) => event.eventType === 'LOOP_ITERATION_STARTED').map(({ event, details }, i) => {
      const finish = iterations.find(item => item.event.stepOrder > event.stepOrder && item.event.eventType === 'LOOP_ITERATION_FINISHED' && item.details.index === details.index)
      const next = iterations.find(item => item.event.stepOrder > event.stepOrder && item.event.eventType === 'LOOP_ITERATION_STARTED')
      return { ...scope, key: `${scope.key}/${node.id}/${event.stepOrder}`, name: node.name, nodeId: node.id,
        variant: `第 ${typeof details.number === 'number' ? details.number : i + 1} 轮`, document: node.body!, after: event.stepOrder,
        before: Math.min(finish?.event.stepOrder ?? Infinity, next?.event.stepOrder ?? Infinity, scope.before) }
    })
  }
  if (!node.callNodeId) return []
  const calls = new Map<string, TraceScope>()
  for (const { event, calls: path } of events) {
    const frame = path.at(-1)
    if (!inRange(event, scope) || path.length !== scope.calls.length + 1 || !sameCalls(path.slice(0, -1), scope.calls)
        || frame?.callNodeId !== node.callNodeId || calls.has(frame.callId)) continue
    const graph = graphs.find(item => item.chainCode === event.chainCode && item.chainVersion === event.chainVersion)
    if (graph) calls.set(frame.callId, { key: frame.callId, name: node.name, nodeId: node.id, variant: `第 ${calls.size + 1} 次调用 · v${graph.chainVersion}`,
      graph, document: graph.document, calls: path.map(item => item.callId), after: scope.after, before: scope.before })
  }
  return [...calls.values()]
}

export function nodeExecution(node: TraceGraphNode, events: VisualEvent[], status: YcTraceDetailVO['traceStatus']) {
  const related = events.filter(({ event }) => event.nodeId === node.id)
  // Only the business step wrapper defines its outcome/duration. Child operations and dispatch guards do not.
  const lifecycle = related.filter(({ event }) => node.runtimeNodeId != null && event.runtimeNodeId === node.runtimeNodeId && ['NODE_STARTED', 'NODE_SUCCEEDED', 'NODE_FAILED'].includes(event.eventType))
  const last = lifecycle.at(-1)?.event
  const state: NodeState = last?.eventType === 'NODE_FAILED' ? 'FAILED' : last?.eventType === 'NODE_SUCCEEDED' ? 'SUCCEEDED'
    : last && status === 'RUNNING' ? 'RUNNING' : related.length || status !== 'COMPLETE' ? 'UNKNOWN' : 'SKIPPED'
  return { state, events: related.map(item => item.event), durationMs: last?.eventType !== 'NODE_STARTED' ? last?.durationMs : null }
}

export type NodeValue = { state: 'captured'; value: unknown; attempt?: number }
  | { state: 'missing' | 'omitted' | 'skipped' | 'none'; message: string }

export function nodeValue(node: TraceGraphNode, direction: 'input' | 'output', events: VisualEvent[], scope: TraceScope, trace: VisualTrace): NodeValue {
  const state = nodeExecution(node, events, trace.detail.traceStatus).state
  if (state === 'SKIPPED') return { state: 'skipped', message: '该节点未执行' }
  const refs = direction === 'input' ? node.inputData : node.outputData
  for (const ref of refs) {
    const related = events.filter(item => item.event.runtimeNodeId === ref.runtimeNodeId)
    const record = related.findLast(item => item.event.eventType === ref.eventType)
    if (!record) continue
    // Never display an earlier attempt's result as the final failed attempt's output.
    if (record.event.attempt < Math.max(...related.map(item => item.event.attempt))) continue
    if (record.details.omitted === true || record.details.valuesOmitted === true) {
      return { state: 'omitted', message: '该值因记录限制未保存' }
    }
    if (Object.hasOwn(record.details, ref.field)) return { state: 'captured', value: record.details[ref.field], attempt: record.event.attempt }
  }
  if (['IF', 'SWITCH', 'JUMP', 'BREAK', 'HALT'].includes(node.kind) && !refs.length) {
    if (direction === 'output') {
      const paths = executedEdges(scope.document, events)
      const edge = scope.document.edges.find(item => item.source === node.id && paths.includes(item.id))
      if (edge) return { state: 'captured', value: { branch: edge.port ?? 'NEXT', nextNodeId: edge.target } }
    }
    return { state: 'none', message: direction === 'input' ? '控制节点无独立业务输入' : '控制节点未产生业务输出' }
  }
  if (direction === 'output' && (state === 'FAILED' || state === 'RUNNING')) {
    return { state: 'missing', message: state === 'RUNNING' ? '节点执行中，尚未产生输出' : '执行失败，未记录已提交的输出' }
  }
  return { state: 'missing', message: '该次执行未记录此值，请重新试跑后查看' }
}

export function executedEdges(document: TraceGraphDocument, events: VisualEvent[]): string[] {
  const succeeded = new Set(events.filter(({ event }) => event.eventType === 'NODE_SUCCEEDED').map(({ event }) => event.runtimeNodeId))
  return document.edges.filter(edge => edge.runtimeNodeId && succeeded.has(edge.runtimeNodeId)).map(edge => edge.id)
}

export function canvasDocument(document: TraceGraphDocument): BusinessFlowDocument {
  return {
    documentVersion: '2.0', inputSchema: { type: 'object' }, outputSchema: { type: 'object' },
    nodes: document.nodes.map(node => ({ id: node.id, name: node.name, kind: node.kind, x: node.x, y: node.y, inputs: {},
      cases: node.kind === 'SWITCH' ? document.edges.filter(edge => edge.source === node.id && edge.port && edge.port !== 'DEFAULT').map(edge => edge.port!) : undefined,
      loop: node.body ? { maxIterations: 1, body: canvasDocument(node.body) } : undefined })),
    edges: document.edges.map(edge => ({ id: edge.id, source: edge.source, target: edge.target, port: edge.port ?? undefined }))
  }
}
