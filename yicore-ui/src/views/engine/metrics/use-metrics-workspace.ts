/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { computed, onScopeDispose, ref } from 'vue'

import {
  fetchMetricsChainTop,
  fetchMetricsDecisionRules,
  fetchMetricsNodeTop,
  fetchMetricsOverview,
  fetchMetricsTrend,
  type YcMetricsChainTopVO,
  type YcMetricsNodeTopVO,
  type YcDecisionRuleMetricVO,
  type YcMetricsOverviewVO,
  type YcMetricsQueryDTO,
  type YcMetricsTrendPointVO
} from '@/api/engine/metrics'
import {
  beginRequest,
  cancelRequest,
  createRequestOwner,
  ownsRequest
} from '@/utils/request-owner'

export interface MetricsRequestPorts {
  fetchOverview(query: YcMetricsQueryDTO, signal: AbortSignal): Promise<YcMetricsOverviewVO>
  fetchTrend(query: YcMetricsQueryDTO, signal: AbortSignal): Promise<YcMetricsTrendPointVO[]>
  fetchChainTop(query: YcMetricsQueryDTO, signal: AbortSignal): Promise<YcMetricsChainTopVO[]>
  fetchNodeTop(query: YcMetricsQueryDTO, signal: AbortSignal): Promise<YcMetricsNodeTopVO[]>
  fetchDecisionRules?(query: YcMetricsQueryDTO, signal: AbortSignal): Promise<YcDecisionRuleMetricVO[]>
}

const defaultPorts: MetricsRequestPorts = {
  fetchOverview: fetchMetricsOverview,
  fetchTrend: fetchMetricsTrend,
  fetchChainTop: fetchMetricsChainTop,
  fetchNodeTop: fetchMetricsNodeTop,
  fetchDecisionRules: fetchMetricsDecisionRules
}

const querySnapshot = (query: YcMetricsQueryDTO): YcMetricsQueryDTO => {
  return Object.freeze({ ...query })
}

export function useMetricsWorkspace(ports: MetricsRequestPorts = defaultPorts) {
  const summaryOwner = createRequestOwner()
  const nodeTopOwner = createRequestOwner()
  const decisionRulesOwner = createRequestOwner()

  const summaryLoading = ref(false)
  const nodeTopLoading = ref(false)
  const summaryError = ref('')
  const nodeTopError = ref('')
  const decisionRulesLoading = ref(false)
  const decisionRulesError = ref('')
  const decisionRuleMetrics = ref<YcDecisionRuleMetricVO[]>([])
  const overview = ref<YcMetricsOverviewVO | null>(null)
  const trendList = ref<YcMetricsTrendPointVO[]>([])
  const chainTopList = ref<YcMetricsChainTopVO[]>([])
  const nodeTopList = ref<YcMetricsNodeTopVO[]>([])
  const loading = computed(() => summaryLoading.value || nodeTopLoading.value || decisionRulesLoading.value)

  const loadSummary = async (query: YcMetricsQueryDTO): Promise<void> => {
    const snapshot = querySnapshot(query)
    const { sequence, controller } = beginRequest(summaryOwner)
    summaryLoading.value = true
    summaryError.value = ''
    overview.value = null
    trendList.value = []
    chainTopList.value = []
    try {
      const [nextOverview, nextTrend, nextChainTop] = await Promise.all([
        ports.fetchOverview(snapshot, controller.signal),
        ports.fetchTrend(snapshot, controller.signal),
        ports.fetchChainTop(snapshot, controller.signal)
      ])
      if (!ownsRequest(summaryOwner, sequence, controller)) return
      overview.value = nextOverview
      trendList.value = nextTrend
      chainTopList.value = nextChainTop
    } catch {
      if (!ownsRequest(summaryOwner, sequence, controller)) return
      summaryError.value = '指标摘要加载失败，请重试'
    } finally {
      if (ownsRequest(summaryOwner, sequence, controller)) {
        summaryOwner.controller = null
        summaryLoading.value = false
      }
    }
  }

  const loadNodeTop = async (query: YcMetricsQueryDTO): Promise<void> => {
    const snapshot = querySnapshot(query)
    const { sequence, controller } = beginRequest(nodeTopOwner)
    nodeTopLoading.value = true
    nodeTopError.value = ''
    nodeTopList.value = []
    try {
      const nextNodeTop = await ports.fetchNodeTop(snapshot, controller.signal)
      if (!ownsRequest(nodeTopOwner, sequence, controller)) return
      nodeTopList.value = nextNodeTop
    } catch {
      if (!ownsRequest(nodeTopOwner, sequence, controller)) return
      nodeTopError.value = '节点排行加载失败，请重试'
    } finally {
      if (ownsRequest(nodeTopOwner, sequence, controller)) {
        nodeTopOwner.controller = null
        nodeTopLoading.value = false
      }
    }
  }

  const loadDecisionRules = async (query: YcMetricsQueryDTO): Promise<void> => {
    const fetch = ports.fetchDecisionRules
    if (!fetch) { decisionRuleMetrics.value = []; decisionRulesError.value = ''; return }
    const snapshot = querySnapshot(query)
    const { sequence, controller } = beginRequest(decisionRulesOwner)
    decisionRulesLoading.value = true
    decisionRulesError.value = ''
    decisionRuleMetrics.value = []
    try {
      const result = await fetch(snapshot, controller.signal)
      if (!ownsRequest(decisionRulesOwner, sequence, controller)) return
      decisionRuleMetrics.value = result
    } catch {
      if (!ownsRequest(decisionRulesOwner, sequence, controller)) return
      decisionRulesError.value = '规则命中指标加载失败，请重试'
    } finally {
      if (ownsRequest(decisionRulesOwner, sequence, controller)) {
        decisionRulesOwner.controller = null
        decisionRulesLoading.value = false
      }
    }
  }

  const loadAll = async (query: YcMetricsQueryDTO): Promise<void> => {
    await Promise.all([loadSummary(query), loadNodeTop(query), loadDecisionRules(query)])
  }

  const cancelAll = (): void => {
    cancelRequest(summaryOwner)
    cancelRequest(nodeTopOwner)
    cancelRequest(decisionRulesOwner)
    summaryLoading.value = false
    nodeTopLoading.value = false
    decisionRulesLoading.value = false
  }

  onScopeDispose(cancelAll)

  return {
    loading,
    summaryLoading,
    nodeTopLoading,
    summaryError,
    nodeTopError,
    decisionRulesLoading,
    decisionRulesError,
    overview,
    trendList,
    chainTopList,
    nodeTopList,
    decisionRuleMetrics,
    loadAll,
    loadNodeTop,
    cancelAll
  }
}
