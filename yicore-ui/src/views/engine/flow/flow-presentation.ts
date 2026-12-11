/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import type { YcActionSubjectVO } from '@/api/engine/action'
import type { BusinessFlowNode } from '@/types/engine/business-flow'
import { nodeLabels } from './flow-model'

export function nodePresentation(node: BusinessFlowNode, component: boolean, subjects: YcActionSubjectVO[]) {
  const title = `${node.name}（${node.id}）`
  if (node.kind === 'ATOMIC' && node.capability === 'actionTrigger') {
    const code = typeof node.config?.actionCode === 'string' ? node.config.actionCode : ''
    const action = subjects.find(subject => subject.code === node.config?.subjectCode)?.actions?.find(item => item.code === code)
    return { title, subtitle: code ? action?.name || code : '请选择触发动作' }
  }
  const label = component ? ({ START: '组件输入', END: '组件输出', MAP: '清洗与映射' }[node.kind as 'START' | 'END' | 'MAP'] ?? nodeLabels[node.kind]) : nodeLabels[node.kind]
  return { title, subtitle: node.kind === 'ATOMIC' || node.name === label ? '' : label }
}

export function matchesNode(node: BusinessFlowNode, query: string, component: boolean, subjects: YcActionSubjectVO[]) {
  const { title, subtitle } = nodePresentation(node, component, subjects)
  return `${title} ${subtitle} ${node.config?.actionCode ?? ''}`.toLowerCase().includes(query.trim().toLowerCase())
}
