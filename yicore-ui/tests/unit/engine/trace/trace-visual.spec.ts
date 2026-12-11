/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { describe, expect, it, vi } from 'vitest'
import { canvasDocument, childScopes, executedEdges, loadVisualTrace, nodeExecution, nodeValue, rootScope, scopeEvents, visualEvents } from '../../../../src/views/engine/trace/modules/trace-visual'
import { visualTraceFixture } from '../../../helpers/trace-visual-fixture'
import { parseTraceDetail } from '../../../../src/utils/engine/trace-parser'

function fixture() {
  const detail = visualTraceFixture()
  const root = rootScope({ detail, steps: detail.steps, graphs: detail.graphs! })!
  const events = visualEvents(detail.steps)
  const component = childScopes(root, root.document.nodes[2]!, events, detail.graphs!)[0]!
  const iterations = childScopes(component, component.document.nodes[1]!, events, detail.graphs!)
  return { detail, root, events, component, iterations }
}

describe('Visual execution trace', () => {
  it('parses recursive historical layouts and preserves runtime identities', () => {
    const { detail } = fixture()
    const parsed = parseTraceDetail(detail)
    expect(parsed.graphs?.[1]?.document.nodes[1]?.body?.nodes[1]?.name).toBe('查询短信状态')
    expect(parsed.steps[81]?.runtimeNodeId).toBe('S_123456-execute')
  })

  it('loads every page and merges component layouts that appear after the first page', async () => {
    const { detail } = fixture()
    const first = { ...detail, hasMore: true, steps: detail.steps.slice(0, 100), graphs: [detail.graphs![0]!] }
    const fetchPage = vi.fn().mockResolvedValue({ ...detail, steps: detail.steps.slice(100) })
    const result = await loadVisualTrace(first, new AbortController().signal, () => {}, fetchPage)
    expect(fetchPage.mock.calls[0]?.[2]).toBe(100)
    expect(result.steps).toHaveLength(detail.steps.length)
    expect(result.graphs).toHaveLength(2)
  })

  it('rejects failed, stalled, truncated and mismatched event pages', async () => {
    const { detail } = fixture()
    const first = { ...detail, hasMore: true, steps: detail.steps.slice(0, 100) }
    for (const page of [first, { ...detail, steps: [] }, { ...detail, id: 'different-execution' }]) {
      await expect(loadVisualTrace(first, new AbortController().signal, () => {}, vi.fn().mockResolvedValue(page))).rejects.toThrow()
    }
    await expect(loadVisualTrace(first, new AbortController().signal, () => {}, vi.fn().mockRejectedValue(new Error('offline')))).rejects.toThrow('offline')
  })

  it('discards a response arriving after trace selection is cancelled', async () => {
    const { detail } = fixture()
    const controller = new AbortController()
    const fetchPage = vi.fn().mockImplementation(async () => { controller.abort(); return detail })
    await expect(loadVisualTrace({ ...detail, hasMore: true, steps: detail.steps.slice(0, 100) }, controller.signal, () => {}, fetchPage)).rejects.toThrow()
  })

  it('uses business lifecycle outcomes and durations, excluding guards and nested wrappers', () => {
    const { root, events } = fixture()
    const current = scopeEvents(root, events)
    expect(nodeExecution(root.document.nodes[0]!, current, 'COMPLETE')).toMatchObject({ state: 'SUCCEEDED', durationMs: 12 })
    expect(nodeExecution(root.document.nodes[3]!, current, 'COMPLETE').state).toBe('SKIPPED')
    current.push({ event: { ...current[0]!.event, nodeId: 'S_123456', runtimeNodeId: 'root-wrapper', eventType: 'NODE_FAILED', durationMs: 999 }, calls: [], details: {} })
    expect(nodeExecution(root.document.nodes[0]!, current, 'COMPLETE')).toMatchObject({ state: 'SUCCEEDED', durationMs: 12 })
    const failed = current.find(item => item.event.runtimeNodeId === 'C_123456-execute' && item.event.eventType === 'NODE_SUCCEEDED')!
    failed.event.eventType = 'NODE_FAILED'
    expect(nodeExecution(root.document.nodes[2]!, current, 'COMPLETE').state).toBe('FAILED')
  })

  it('does not call missing events skipped or stopped executions running', () => {
    const { root, events } = fixture()
    const node = root.document.nodes[0]!
    expect(nodeExecution(node, [], 'INCOMPLETE').state).toBe('UNKNOWN')
    const started = scopeEvents(root, events).filter(item => item.event.runtimeNodeId === node.runtimeNodeId && item.event.eventType === 'NODE_STARTED')
    expect(nodeExecution(node, started, 'RUNNING').state).toBe('RUNNING')
    expect(nodeExecution(node, started, 'COMPLETE').state).toBe('UNKNOWN')
  })

  it('highlights only the recorded branch even when both edges join the same target', () => {
    const { root, events } = fixture()
    root.document.edges[2]!.target = root.document.edges[1]!.target
    const edges = executedEdges(root.document, scopeEvents(root, events))
    expect(edges).toContain('I_123456-C_123456')
    expect(edges).not.toContain('I_123456-M_123456')
  })

  it('isolates component calls and loop iterations, preserving loop layout and branch ports', () => {
    const { detail, root, events, component, iterations } = fixture()
    expect(scopeEvents(root, events).every(item => item.event.chainCode === 'complete')).toBe(true)
    expect(component.graph.chainVersion).toBe('3')
    expect(iterations.map(scope => scope.variant)).toEqual(['第 1 轮', '第 2 轮'])
    const first = scopeEvents(iterations[0]!, events), second = scopeEvents(iterations[1]!, events)
    expect(first.at(-1)!.event.stepOrder).toBeLessThan(second[0]!.event.stepOrder)
    expect(first.filter(item => item.event.runtimeNodeId === 'A_123456-execute')).toHaveLength(4)
    const copy = events.filter(item => item.calls.length).map(item => ({ ...item, calls: [{ callId: 'call-2', callNodeId: 'component-call' }], event: { ...item.event, stepOrder: item.event.stepOrder + 1000 } }))
    const calls = childScopes(root, root.document.nodes[2]!, [...events, ...copy], detail.graphs!)
    expect(calls).toHaveLength(2)
    expect(scopeEvents(calls[0]!, [...events, ...copy]).length).toBe(scopeEvents(component, events).length)
    expect(scopeEvents(calls[1]!, [...events, ...copy]).every(item => item.calls[0]?.callId === 'call-2')).toBe(true)
    expect(canvasDocument(component.document).nodes[1]?.loop?.body.nodes).toHaveLength(3)
  })

  it('does not expose component drilldown without an authorized historical layout', () => {
    const { root, events } = fixture()
    expect(childScopes(root, root.document.nodes[2]!, events, [root.graph])).toEqual([])
  })

  it('bounds an incomplete iteration at the next iteration and isolates nested loops', () => {
    const { detail, events, component, iterations } = fixture()
    const withoutFinish = events.filter(item => !(item.event.eventType === 'LOOP_ITERATION_FINISHED' && item.details.index === 0))
    const bounded = childScopes(component, component.document.nodes[1]!, withoutFinish, detail.graphs!)
    expect(scopeEvents(bounded[0]!, withoutFinish).every(item => item.event.stepOrder < bounded[1]!.after)).toBe(true)
    const outer = iterations[0]!
    const innerNode = { ...component.document.nodes[1]!, id: 'nested-loop' }
    const innerEvents = scopeEvents(outer, events)
    const start = { ...innerEvents[0]!, details: { index: 0, number: 1 }, event: { ...innerEvents[0]!.event, nodeId: 'nested-loop', eventType: 'LOOP_ITERATION_STARTED' as const } }
    const finish = { ...innerEvents.at(-1)!, details: { index: 0, number: 1 }, event: { ...innerEvents.at(-1)!.event, nodeId: 'nested-loop', eventType: 'LOOP_ITERATION_FINISHED' as const } }
    const nested = childScopes(outer, innerNode, [...events, start, finish], detail.graphs!)
    expect(nested).toHaveLength(1)
    expect(nested[0]!.after).toBeGreaterThan(outer.after)
    expect(nested[0]!.before).toBeLessThan(outer.before)
  })

  it('shows recorded component input/output and the selected loop iteration only', () => {
    const { detail, root, events, iterations } = fixture()
    const trace = { detail, steps: detail.steps, graphs: detail.graphs! }
    const current = scopeEvents(root, events), component = root.document.nodes[2]!
    expect(nodeValue(component, 'input', current, root, trace)).toMatchObject({ state: 'captured', value: { phone: '13800138000' } })
    expect(nodeValue(component, 'output', current, root, trace)).toMatchObject({ state: 'captured', value: { messageId: 'demo-message' } })
    iterations.forEach((scope, index) => {
      expect(nodeValue(scope.document.nodes[1]!, 'output', scopeEvents(scope, events), scope, trace)).toMatchObject({ state: 'captured', value: { attempt: index + 1 } })
    })
  })

  it('distinguishes null, false, zero and empty data from missing, omitted and skipped data', () => {
    const { detail, root, events, iterations } = fixture()
    const trace = { detail, steps: detail.steps, graphs: detail.graphs! }, scope = iterations[0]!, node = scope.document.nodes[1]!
    const current = scopeEvents(scope, events), output = current.find(item => item.event.nodeId === node.id && item.event.eventType === 'NODE_OUTPUT')!
    for (const value of [null, false, 0, '', {}, []]) {
      output.details = { value }
      expect(nodeValue(node, 'output', current, scope, trace)).toMatchObject({ state: 'captured', value })
    }
    output.details = { omitted: true }
    expect(nodeValue(node, 'output', current, scope, trace).state).toBe('omitted')
    expect(nodeValue(node, 'output', current.filter(item => item !== output), scope, trace).state).toBe('missing')
    expect(nodeValue(root.document.nodes[3]!, 'input', scopeEvents(root, events), root, trace).state).toBe('skipped')
  })

  it('does not show an older attempt output for the final failed attempt', () => {
    const { detail, events, iterations } = fixture()
    const trace = { detail, steps: detail.steps, graphs: detail.graphs! }, scope = iterations[0]!, node = scope.document.nodes[1]!
    const current = scopeEvents(scope, events)
    const input = current.find(item => item.event.nodeId === node.id && item.event.eventType === 'NODE_INPUT')!
    current.push({ ...input, event: { ...input.event, attempt: 2, stepOrder: current.at(-1)!.event.stepOrder + 1 } })
    expect(nodeValue(node, 'output', current, scope, trace).state).toBe('missing')
  })

  it('reads boundary values from node events and leaves unrecorded values missing', () => {
    const { detail, root, events } = fixture()
    detail.requestJson = '{"userId":2}'; detail.responseJson = '{"output":{"sent":false}}'
    const trace = { detail, steps: detail.steps, graphs: detail.graphs! }, current = scopeEvents(root, events)
    expect(nodeValue(root.document.nodes[0]!, 'input', current, root, trace)).toMatchObject({ state: 'captured', value: { userId: 1 } })
    expect(nodeValue(root.document.nodes.at(-1)!, 'output', current, root, trace)).toMatchObject({ state: 'captured', value: { sent: true } })
    const withoutValues = current.filter(item => !['NODE_INPUT', 'NODE_OUTPUT'].includes(item.event.eventType))
    expect(nodeValue(root.document.nodes[0]!, 'input', withoutValues, root, trace).state).toBe('missing')
    expect(nodeValue(root.document.nodes.at(-1)!, 'output', withoutValues, root, trace).state).toBe('missing')
  })
})
