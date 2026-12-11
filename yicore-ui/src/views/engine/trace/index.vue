<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div class="art-full-height trace-page">
    <TraceTriageBar
      :active-segment="activeSegment"
      :summary="summary"
      :summary-loading="summaryLoading"
      :summary-error="summaryError"
      :time-preset="timePreset"
      :search-expanded="searchExpanded"
      :refreshing="refreshing"
      @update:active-segment="handleSegmentChange"
      @update:time-preset="handleTimePresetChange"
      @update:search-expanded="searchExpanded = $event"
      @retry-summary="loadBaseData"
      @refresh="refreshWorkspace"
    />

    <div
      id="trace-advanced-search"
      v-show="searchExpanded"
      class="advanced-search"
    >
      <TraceSearch
        v-model="searchForm"
        @search="handleSearch"
        @reset="handleReset"
      />
    </div>

    <main class="trace-workspace" :class="{ 'has-inspector': isDesktop }">
      <TraceInbox
        :rows="rows"
        :selected-trace-id="selectedTraceId"
        :loading="listLoading"
        :error="listError"
        :current-page="currentPage"
        :page-size="pageSize"
        :total="total"
        :empty-message="emptyMessage"
        :slow-threshold-ms="slowThresholdMs"
        @select="selectTrace"
        @retry="loadBaseData"
        @update:page-size="handlePageSizeChange"
        @update:current-page="handleCurrentPageChange"
      />

      <aside
        v-if="isDesktop"
        class="inline-inspector"
        data-testid="trace-inline-inspector"
        aria-label="轨迹详情检查器"
      >
        <TraceDetailPanel
          :detail="detailOpen ? currentDetail : null"
          :loading="detailOpen && detailLoading"
          :error="detailOpen ? detailError : null"
          :show-close="detailOpen"
          @retry="retryDetail"
          @close="detailOpen = false"
        />
      </aside>
    </main>

    <TraceDetailDrawer
      v-if="!isDesktop"
      v-model="detailOpen"
      :detail="currentDetail"
      :loading="detailLoading"
      :error="detailError"
      @retry="retryDetail"
    />
  </div>
</template>

<script setup lang="ts">
  import { ElMessage } from 'element-plus'
  import { useMediaQuery } from '@vueuse/core'
  import { useRoute } from 'vue-router'
  import type { SearchModel } from '@/types/common/ui'
  import {
    fetchTraceDetail,
    fetchTraceList,
    fetchTraceSummary,
    type YcExecLogVO,
    type YcTraceDetailVO,
    type YcTraceQueryDTO,
    type YcTraceSummaryQueryDTO,
    type YcTraceSummaryVO
  } from '@/api/engine/trace'
  import {
    beginRequest,
    cancelRequest,
    createRequestOwner,
    ownsRequest,
    settleRequest
  } from '@/utils/request-owner'
  import TraceDetailDrawer from './modules/trace-detail-drawer.vue'
  import TraceDetailPanel from './modules/trace-detail-panel.vue'
  import TraceInbox from './modules/trace-inbox.vue'
  import TraceSearch from './modules/trace-search.vue'
  import TraceTriageBar from './modules/trace-triage-bar.vue'
  import {
    absoluteTracePresetRange,
    attentionTypeForSegment,
    recentHourRange,
    toAbsoluteTraceTime,
    todayRange,
    type TraceSegment,
    type TraceTimePreset
  } from './modules/trace-workspace'

  defineOptions({ name: 'EngineTrace' })

  const route = useRoute()
  const isDesktop = useMediaQuery('(min-width: 1200px)')

  const activeSegment = ref<TraceSegment>('attention')
  const timePreset = ref<TraceTimePreset>('lastHour')
  const searchExpanded = ref(false)
  const initialNow = new Date()
  const searchForm = ref<SearchModel>({ ...recentHourRange(initialNow) })
  const presetRequestRange = ref(absoluteTracePresetRange('lastHour', initialNow))

  const rows = ref<YcExecLogVO[]>([])
  const listLoading = ref(false)
  const listError = ref<string | null>(null)
  const currentPage = ref(1)
  const pageSize = ref(20)
  const total = ref(0)

  const summary = ref<YcTraceSummaryVO | null>(null)
  const summaryLoading = ref(false)
  const summaryError = ref<string | null>(null)

  const selectedTraceId = ref<string | null>(null)
  const detailOpen = ref(false)
  const currentDetail = ref<YcTraceDetailVO | null>(null)
  const detailLoading = ref(false)
  const detailError = ref<string | null>(null)

  const listOwner = createRequestOwner()
  const summaryOwner = createRequestOwner()
  const detailOwner = createRequestOwner()
  let routeReady = false

  const refreshing = computed(() => listLoading.value || summaryLoading.value)
  const slowThresholdMs = computed(() => summary.value?.slowThresholdMs ?? 5000)
  const emptyMessage = computed(() => {
    const scope = timePreset.value === 'lastHour'
      ? '最近一小时'
      : timePreset.value === 'today' ? '今天' : '当前条件下'
    const category: Record<TraceSegment, string> = {
      attention: '需关注轨迹',
      all: '执行轨迹',
      failed: '失败轨迹',
      slow: '慢调用轨迹',
      abnormal: '异常轨迹'
    }
    return `${scope}没有${category[activeSegment.value]}`
  })

  const textValue = (value: unknown) => {
    if (typeof value !== 'string') return undefined
    const trimmed = value.trim()
    return trimmed || undefined
  }

  const baseFilters = (): YcTraceSummaryQueryDTO => {
    const range = timePreset.value === 'custom'
      ? {
          startTimeFrom: toAbsoluteTraceTime(textValue(searchForm.value.startTimeFrom)),
          startTimeTo: toAbsoluteTraceTime(textValue(searchForm.value.startTimeTo))
        }
      : presetRequestRange.value
    return {
      traceId: textValue(searchForm.value.traceId),
      chainName: textValue(searchForm.value.chainName),
      operatorName: textValue(searchForm.value.operatorName),
      ...range
    }
  }

  const listQuery = (): YcTraceQueryDTO => {
    const filters = baseFilters()
    return {
      ...filters,
      current: currentPage.value,
      size: pageSize.value,
      attentionType: attentionTypeForSegment(activeSegment.value),
      sortMode: filters.traceId ? 'RECENT' : 'RISK'
    }
  }

  const loadList = async () => {
    const { sequence, controller } = beginRequest(listOwner)
    listLoading.value = true
    listError.value = null
    try {
      const response = await fetchTraceList(listQuery(), controller.signal)
      if (!ownsRequest(listOwner, sequence, controller)) return
      rows.value = response.list
      total.value = response.total
      if (typeof response.current === 'number') currentPage.value = response.current
      if (typeof response.size === 'number') pageSize.value = response.size
    } catch {
      if (!ownsRequest(listOwner, sequence, controller)) return
      rows.value = []
      total.value = 0
      listError.value = '请检查网络或稍后重试'
    } finally {
      if (settleRequest(listOwner, sequence, controller)) {
        listLoading.value = false
      }
    }
  }

  const loadSummary = async () => {
    const { sequence, controller } = beginRequest(summaryOwner)
    summaryLoading.value = true
    summaryError.value = null
    try {
      const response = await fetchTraceSummary(baseFilters(), controller.signal)
      if (!ownsRequest(summaryOwner, sequence, controller)) return
      summary.value = response
    } catch {
      if (!ownsRequest(summaryOwner, sequence, controller)) return
      summary.value = null
      summaryError.value = '分类计数请求失败'
    } finally {
      if (settleRequest(summaryOwner, sequence, controller)) {
        summaryLoading.value = false
      }
    }
  }

  const loadBaseData = async () => {
    if (timePreset.value !== 'custom') setPresetRange(timePreset.value)
    await Promise.all([loadList(), loadSummary()])
  }

  const loadDetail = async (traceId: string) => {
    const { sequence, controller } = beginRequest(detailOwner)
    detailLoading.value = true
    detailError.value = null
    currentDetail.value = null
    try {
      const response = await fetchTraceDetail(traceId, controller.signal)
      if (!ownsRequest(detailOwner, sequence, controller)) return
      currentDetail.value = response
    } catch {
      if (!ownsRequest(detailOwner, sequence, controller)) return
      detailError.value = '请检查网络或稍后重试'
    } finally {
      if (settleRequest(detailOwner, sequence, controller)) {
        detailLoading.value = false
      }
    }
  }

  const selectTrace = (row: YcExecLogVO) => {
    const traceId = textValue(row.traceId)
    if (!traceId) {
      ElMessage.warning('traceId 为空')
      return
    }
    selectedTraceId.value = traceId
    detailOpen.value = true
    void loadDetail(traceId)
  }

  const retryDetail = () => {
    if (selectedTraceId.value) void loadDetail(selectedTraceId.value)
  }

  const handleSegmentChange = (segment: TraceSegment) => {
    if (activeSegment.value === segment) return
    activeSegment.value = segment
    currentPage.value = 1
    void loadBaseData()
  }

  const setPresetRange = (preset: Exclude<TraceTimePreset, 'custom'>) => {
    const now = new Date()
    Object.assign(searchForm.value, preset === 'lastHour' ? recentHourRange(now) : todayRange(now))
    presetRequestRange.value = absoluteTracePresetRange(preset, now)
  }

  const handleTimePresetChange = (preset: TraceTimePreset) => {
    timePreset.value = preset
    if (preset === 'custom') {
      searchExpanded.value = true
      return
    }
    currentPage.value = 1
    void loadBaseData()
  }

  const handleSearch = (params: SearchModel) => {
    searchForm.value = { ...searchForm.value, ...params }
    timePreset.value = 'custom'
    currentPage.value = 1
    void loadBaseData()
  }

  const handleReset = () => {
    searchForm.value = {}
    activeSegment.value = 'attention'
    timePreset.value = 'lastHour'
    currentPage.value = 1
    void loadBaseData()
  }

  const handlePageSizeChange = (value: number) => {
    pageSize.value = value
    currentPage.value = 1
    void loadBaseData()
  }

  const handleCurrentPageChange = (value: number) => {
    currentPage.value = value
    void loadBaseData()
  }

  const refreshWorkspace = () => {
    const requests: Promise<unknown>[] = [loadBaseData()]
    if (detailOpen.value && selectedTraceId.value) {
      requests.push(loadDetail(selectedTraceId.value))
    }
    void Promise.all(requests)
  }

  const focusSelectedRow = async () => {
    const traceId = selectedTraceId.value
    if (!traceId) return
    await nextTick()
    document.querySelector<HTMLButtonElement>(
      `[data-trace-id="${CSS.escape(traceId)}"]`
    )?.focus()
  }

  const applyRouteQuery = async () => {
    const traceId = textValue(route.query.traceId)
    currentPage.value = 1
    if (!traceId) {
      searchForm.value = {}
      activeSegment.value = 'attention'
      timePreset.value = 'lastHour'
      detailOpen.value = false
      selectedTraceId.value = null
      currentDetail.value = null
      await loadBaseData()
      return
    }

    searchForm.value = { traceId }
    activeSegment.value = 'all'
    timePreset.value = 'custom'
    selectedTraceId.value = traceId
    detailOpen.value = true
    await Promise.all([loadList(), loadSummary(), loadDetail(traceId)])
  }

  watch(detailOpen, (visible, previous) => {
    if (!visible && previous) {
      cancelRequest(detailOwner)
      detailLoading.value = false
      void focusSelectedRow()
    }
  })

  watch(
    () => route.query.traceId,
    () => {
      if (routeReady) void applyRouteQuery()
    }
  )

  onMounted(async () => {
    routeReady = true
    await applyRouteQuery()
  })

  onUnmounted(() => {
    cancelRequest(listOwner)
    cancelRequest(summaryOwner)
    cancelRequest(detailOwner)
  })
</script>

<style scoped>
  .trace-page {
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 12px;
  }

  .advanced-search {
    min-width: 0;
  }

  .trace-workspace {
    min-width: 0;
    min-height: 540px;
    height: calc(100vh - 284px);
    height: calc(100dvh - 284px);
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    gap: 12px;
  }

  .trace-workspace.has-inspector {
    grid-template-columns: minmax(380px, 42%) minmax(0, 58%);
  }

  .inline-inspector {
    min-width: 0;
    min-height: 0;
    border: 1px solid var(--yc-color-border);
    border-radius: var(--yc-radius-panel);
    overflow: hidden;
    background: var(--yc-color-surface);
  }

  @media (max-width: 1199px) {
    .trace-workspace {
      min-height: 520px;
      height: calc(100vh - 280px);
      height: calc(100dvh - 280px);
    }
  }

  @media (max-width: 767px) {
    .trace-page {
      gap: 8px;
    }

    .trace-workspace {
      min-height: 480px;
      height: auto;
    }
  }
</style>
