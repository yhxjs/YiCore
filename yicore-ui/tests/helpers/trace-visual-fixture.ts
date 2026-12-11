/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import type { TraceGraph, TraceGraphNode, YcExecStepVO, YcTraceDetailVO } from '../../src/api/engine/trace'

export function visualTraceFixture(): YcTraceDetailVO {
  const node = (id: string, name: string, kind: TraceGraphNode['kind'], x: number, y: number): TraceGraphNode => ({ id, name, kind, x, y, runtimeNodeId: `${id}-execute`,
    inputData: [{ runtimeNodeId: `${id}-execute`, eventType: 'NODE_INPUT', field: 'value' }],
    outputData: [{ runtimeNodeId: `${id}-execute`, eventType: 'NODE_OUTPUT', field: 'value' }] })
  const edge = (source: string, target: string, port = 'NEXT') => ({ id: `${source}-${target}`, source, target, port, runtimeNodeId: `${source}-${port}-route` })
  const component: TraceGraphNode = { ...node('C_123456', '短信通知', 'COMPONENT', 260, 400), callNodeId: 'component-call',
    inputData: [{ runtimeNodeId: 'C_123456-execute', eventType: 'NODE_STARTED', field: 'publicInput' }],
    outputData: [{ runtimeNodeId: 'C_123456-execute', eventType: 'NODE_SUCCEEDED', field: 'publicOutput' }] }
  const loop = { ...node('F_123456', '轮询回执', 'FOR', 260, 260), body: {
    nodes: [node('S_333333', '循环输入', 'START', 260, 100), node('A_123456', '查询短信状态', 'ATOMIC', 260, 260), node('E_333333', '循环输出', 'END', 260, 420)],
    edges: [edge('S_333333', 'A_123456'), edge('A_123456', 'E_333333')]
  } }
  const graphs: TraceGraph[] = [
    { chainCode: 'complete', chainVersion: '7', document: {
      nodes: [node('S_123456', '流程输入', 'START', 260, 100), node('I_123456', '是否发送', 'IF', 260, 250), component,
        node('M_123456', '无需发送', 'MAP', 580, 400), node('E_123456', '流程输出', 'END', 260, 580)],
      edges: [edge('S_123456', 'I_123456'), edge('I_123456', 'C_123456', 'TRUE'), edge('I_123456', 'M_123456', 'FALSE'), edge('C_123456', 'E_123456'), edge('M_123456', 'E_123456')]
    } },
    { chainCode: 'sms', chainVersion: '3', document: {
      nodes: [node('S_222222', '组件输入', 'START', 260, 100), loop, node('E_222222', '组件输出', 'END', 260, 420)],
      edges: [edge('S_222222', 'F_123456'), edge('F_123456', 'E_222222')]
    } }
  ]
  const steps: YcExecStepVO[] = []
  const callPath = [{ callId: 'call-1', callNodeId: 'component-call' }]
  function emit(nodeId: string | null, eventType: YcExecStepVO['eventType'], child = false, runtimeNodeId = nodeId ? `${nodeId}-execute` : null, details: Record<string, unknown> = {}) {
    steps.push({ traceId: 'trace-execution-complete', execId: '41', stepOrder: steps.length + 1, nodeId, runtimeNodeId, eventType, attempt: 1,
      chainCode: child ? 'sms' : 'complete', chainVersion: child ? '3' : '7', durationMs: eventType === 'NODE_SUCCEEDED' ? 12 : null,
      detailJson: JSON.stringify({ ...details, ...(child ? { callPath } : {}) }) })
  }
  let receiptAttempt = 0
  function complete(id: string, child = false, route?: string) {
    emit(id, 'NODE_STARTED', child)
    if (id === 'S_123456') emit(id, 'NODE_INPUT', child, `${id}-execute`, { value: { userId: 1 } })
    if (id === 'E_123456') emit(id, 'NODE_OUTPUT', child, `${id}-execute`, { value: { sent: true } })
    if (id === 'A_123456') {
      emit(id, 'NODE_INPUT', child, `${id}-execute`, { value: { messageId: 'demo-message' } })
      emit(id, 'NODE_OUTPUT', child, `${id}-execute`, { value: { status: 'SIMULATED', attempt: ++receiptAttempt } })
    }
    emit(id, 'NODE_SUCCEEDED', child)
    if (route) emit(id, 'NODE_SUCCEEDED', child, `${id}-${route}-route`)
  }
  emit(null, 'CHAIN_STARTED')
  for (let i = 0; i < 80; i++) emit(null, 'CONTEXT_PATCH_APPLIED')
  complete('S_123456', false, 'NEXT')
  complete('I_123456', false, 'TRUE')
  emit('C_123456', 'NODE_STARTED', false, 'C_123456-execute', { publicInput: { phone: '13800138000' } })
  emit(null, 'CHAIN_STARTED', true)
  complete('S_222222', true, 'NEXT')
  emit('F_123456', 'NODE_STARTED', true)
  for (let index = 0; index < 2; index++) {
    emit('F_123456', 'LOOP_ITERATION_STARTED', true, 'loop-runtime', { index, number: index + 1 })
    complete('S_333333', true, 'NEXT'); complete('A_123456', true, 'NEXT'); complete('E_333333', true)
    emit('F_123456', 'LOOP_ITERATION_FINISHED', true, 'loop-runtime', { index, number: index + 1, outcome: 'SUCCESS' })
  }
  emit('F_123456', 'NODE_SUCCEEDED', true)
  emit('F_123456', 'NODE_SUCCEEDED', true, 'F_123456-NEXT-route')
  complete('E_222222', true)
  emit(null, 'CHAIN_FINISHED', true)
  emit('C_123456', 'NODE_SUCCEEDED', false, 'C_123456-execute', { publicOutput: { messageId: 'demo-message' } })
  emit('C_123456', 'NODE_SUCCEEDED', false, 'C_123456-NEXT-route')
  emit('dispatch-skipped', 'NODE_SUCCEEDED', false, '__dispatch')
  complete('E_123456')
  emit(null, 'CHAIN_FINISHED')
  return { id: '41', traceId: 'trace-execution-complete', chainName: '订单发布', chainCode: 'complete', chainVersion: '7',
    compiledHash: 'sha256:complete-v7', traceStatus: 'COMPLETE', success: 1, lastEventSequence: steps.length,
    stepTotal: steps.length, hasMore: false, steps, graphs }
}
