/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { onScopeDispose, ref } from 'vue'
import { fetchBusinessComponentContract, fetchBusinessComponentVersions, type BusinessComponent } from '@/api/engine/business-component'
import { fetchOperationContract, fetchOperationVersions, type OperationContract } from '@/api/engine/data-access'
import type { BusinessFlowDocument } from '@/types/engine/business-flow'
import { beginRequest, cancelRequest, createRequestOwner, ownsRequest, settleRequest } from '@/utils/request-owner'
import { allNodes } from './flow-model'

/** Document replacement invalidates both pending contracts and version-list responses. */
export function useFlowReferenceContracts() {
  const known = ref<BusinessComponent[]>([]), knownOperations = ref<OperationContract[]>([])
  const loading = ref(false), error = ref(''), owner = createRequestOwner()
  let disposed = false
  function remember(values: BusinessComponent[]) {
    const all = new Map(known.value.map(c => [`${c.code}:${c.version}`, c]))
    values.forEach(c => all.set(`${c.code}:${c.version}`, c)); known.value = [...all.values()]
  }
  function rememberOperations(values: OperationContract[]) {
    const all = new Map(knownOperations.value.map(o => [`${o.code}:${o.version}`, o]))
    values.forEach(o => all.set(`${o.code}:${o.version}`, o)); knownOperations.value = [...all.values()]
  }
  async function load(document: BusinessFlowDocument) {
    if (disposed) return
    const { sequence, controller } = beginRequest(owner)
    loading.value = true; error.value = ''; known.value = []; knownOperations.value = []
    const nodes = allNodes(document)
    const references = new Map(nodes.filter(n => n.componentCode && n.componentVersion).map(n => [`${n.componentCode}:${n.componentVersion}`, { code: n.componentCode!, version: n.componentVersion! }]))
    const operations = new Map(nodes.filter(n => n.kind === 'DATA' && n.operationCode && n.operationVersion).map(n => [`${n.operationCode}:${n.operationVersion}`, { code: n.operationCode!, version: n.operationVersion! }]))
    try {
      const [components, contracts] = await Promise.all([
        Promise.allSettled([...references.values()].map(r => fetchBusinessComponentContract(r.code, r.version, controller.signal))),
        Promise.allSettled([...operations.values()].map(r => fetchOperationContract(r.code, r.version, controller.signal)))
      ])
      if (!ownsRequest(owner, sequence, controller)) return
      for (const result of components) if (result.status === 'fulfilled') remember([result.value])
      for (const result of contracts) if (result.status === 'fulfilled') rememberOperations([result.value])
      if ([...components, ...contracts].some(result => result.status === 'rejected')) error.value = '部分引用的组件或数据操作版本加载失败或未授权，请重试或检查对应步骤。'
    } finally {
      if (settleRequest(owner, sequence, controller)) loading.value = false
    }
  }
  async function loadComponentVersions(component: BusinessComponent) {
    const sequence = owner.sequence
    try {
      const values = await fetchBusinessComponentVersions(component.id)
      if (!disposed && sequence === owner.sequence) remember(values)
    } catch { if (!disposed && sequence === owner.sequence) error.value = '组件历史版本加载失败，请重试。' }
  }
  async function loadOperationVersions(operation: OperationContract) {
    const sequence = owner.sequence
    try {
      const values = await fetchOperationVersions(operation.id)
      if (!disposed && sequence === owner.sequence) rememberOperations(values)
    } catch { if (!disposed && sequence === owner.sequence) error.value = '数据操作历史版本加载失败，请重试。' }
  }
  onScopeDispose(() => { disposed = true; cancelRequest(owner) })
  return { known, knownOperations, loading, error, remember, rememberOperations, load, loadComponentVersions, loadOperationVersions }
}
