<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div class="art-full-height metrics-page">
    <ElCard class="art-table-card metrics-filter-card" shadow="never">
      <ElForm :inline="true" :model="searchForm" class="metrics-filter">
        <ElFormItem label="时间">
          <ElRadioGroup v-model="searchForm.preset" @change="onPresetChange">
            <ElRadioButton value="1h">近 1 小时</ElRadioButton>
            <ElRadioButton value="24h">近 24 小时</ElRadioButton>
            <ElRadioButton value="7d">近 7 天</ElRadioButton>
            <ElRadioButton value="30d">近 30 天</ElRadioButton>
            <ElRadioButton value="custom">自定义</ElRadioButton>
          </ElRadioGroup>
        </ElFormItem>
        <ElFormItem v-if="searchForm.preset === 'custom'">
          <ElDatePicker
            v-model="customRange"
            type="datetimerange"
            :single-panel="isMobile"
            :popper-options="isMobile ? { modifiers: [{ name: 'preventOverflow', options: { altAxis: true, tether: false, padding: 12 } }] } : undefined"
            range-separator="至"
            start-placeholder="开始时间"
            end-placeholder="结束时间"
            value-format="YYYY-MM-DD HH:mm:ss"
            @change="onCustomChange"
          />
        </ElFormItem>
        <ElFormItem label="链名称">
          <ElInput v-model.trim="searchForm.chainName" placeholder="精确匹配" clearable />
        </ElFormItem>
        <ElFormItem label="执行模式">
          <ElSelect v-model="searchForm.executeMode" placeholder="请选择执行模式"
            clearable style="width: 180px">
            <ElOption label="调试执行（debug）" value="debug" />
            <ElOption label="业务执行（biz）" value="biz" />
            <ElOption label="Webhook 执行（webhook）" value="webhook" />
          </ElSelect>
        </ElFormItem>
        <ElFormItem label="业务环境">
          <ElSelect v-model="searchForm.environmentCode" clearable placeholder="全部环境" style="width: 160px">
            <ElOption label="开发" value="development" />
            <ElOption label="测试" value="test" />
            <ElOption label="生产" value="production" />
          </ElSelect>
        </ElFormItem>
        <ElFormItem class="metrics-filter__actions">
          <ElButton type="primary" :loading="loading"
            :disabled="searchForm.preset === 'custom' && !customRangeValid" @click="loadAll">查询</ElButton>
          <ElButton @click="resetSearch">重置</ElButton>
        </ElFormItem>
      </ElForm>
    </ElCard>

    <ElAlert v-if="summaryError" data-testid="metrics-summary-error"
      :title="summaryError" type="error" show-icon :closable="false" />
    <ElAlert v-if="nodeTopError" data-testid="metrics-node-error"
      :title="nodeTopError" type="error" show-icon :closable="false" />

    <section class="metrics-kpi-grid" aria-label="指标总览">
      <div
        v-for="card in primaryOverviewCards"
        :key="card.label"
        class="metrics-kpi"
        data-testid="metrics-kpi"
      >
        <span class="metrics-kpi__label">{{ card.label }}</span>
        <strong class="metrics-kpi__value">{{ card.value }}</strong>
      </div>
    </section>

    <section class="metrics-summary" aria-label="质量与延迟摘要">
      <div v-for="item in overviewSummary" :key="item.label" class="metrics-summary__item">
        <span>{{ item.label }}</span>
        <strong>{{ item.value }}</strong>
      </div>
    </section>

    <section class="metrics-chart-grid" aria-label="趋势图">
      <ElCard class="art-table-card metrics-chart-card" shadow="never" data-testid="metrics-trend-count">
        <div class="metrics-section-heading">
          <h2>调用量趋势</h2>
          <span>{{ trendXAxis.length ? `${trendXAxis.length} 个时间点` : '暂无数据' }}</span>
        </div>
        <ArtLineChart
          height="17rem"
          :data="trendCountData"
          :xAxisData="trendXAxis"
          :showAreaColor="true"
          :showLegend="false"
          :showAxisLine="true"
          :loading="summaryLoading"
        />
      </ElCard>
      <ElCard class="art-table-card metrics-chart-card" shadow="never" data-testid="metrics-trend-rate">
        <div class="metrics-section-heading">
          <h2>成功率趋势 (%)</h2>
          <span>目标 ≥ 95%</span>
        </div>
        <ArtLineChart
          height="17rem"
          :data="trendRateData"
          :xAxisData="trendXAxis"
          :showAreaColor="true"
          :showLegend="false"
          :showAxisLine="true"
          :loading="summaryLoading"
        />
      </ElCard>
    </section>

    <section class="metrics-hotspot-grid" aria-label="热点排行">
      <ElCard class="art-table-card metrics-hotspot-card" shadow="never" data-testid="metrics-chain-hotspot">
        <div class="metrics-section-heading">
          <h2>链热点 TopN</h2>
          <span>按调用量</span>
        </div>
        <div class="metrics-table-wrap">
          <ElTable :data="chainTopList" :loading="summaryLoading" stripe class="metrics-table">
            <ElTableColumn prop="chainName" label="链名称" min-width="160" show-overflow-tooltip />
            <ElTableColumn label="调用" width="90" align="right">
              <template #default="{ row }">{{ fmtCount(row.totalCount) }}</template>
            </ElTableColumn>
            <ElTableColumn label="成功" width="90" align="right">
              <template #default="{ row }">{{ fmtCount(row.successCount) }}</template>
            </ElTableColumn>
            <ElTableColumn label="失败" width="90" align="right">
              <template #default="{ row }">{{ fmtCount(row.failCount) }}</template>
            </ElTableColumn>
            <ElTableColumn label="成功率" width="90" align="right">
              <template #default="{ row }">{{ fmtRate(row.successRate) }}</template>
            </ElTableColumn>
            <ElTableColumn label="平均耗时" width="100" align="right">
              <template #default="{ row }">{{ fmtMs(row.avgDurationMs) }}</template>
            </ElTableColumn>
            <ElTableColumn label="P95" width="90" align="right">
              <template #default="{ row }">{{ fmtPercentile(row.p95DurationMs, row.percentileApproximate) }}</template>
            </ElTableColumn>
          </ElTable>
        </div>
      </ElCard>

      <ElCard class="art-table-card metrics-hotspot-card" shadow="never" data-testid="metrics-node-hotspot">
        <div class="metrics-section-heading">
          <h2>节点热点 TopN</h2>
          <ElRadioGroup v-model="searchForm.orderBy" @change="loadNodeTop">
            <ElRadioButton value="fail">按失败数</ElRadioButton>
            <ElRadioButton value="avgDuration">按耗时</ElRadioButton>
          </ElRadioGroup>
        </div>
        <div class="metrics-table-wrap">
          <ElTable :data="nodeTopList" :row-key="nodeRowKey" :loading="nodeTopLoading" stripe class="metrics-table">
            <ElTableColumn prop="chainCode" label="所属链" min-width="160" show-overflow-tooltip />
            <ElTableColumn prop="nodeId" label="节点 ID" min-width="150" show-overflow-tooltip />
            <ElTableColumn prop="nodeName" label="名称" min-width="130" show-overflow-tooltip />
            <ElTableColumn prop="nodeType" label="类型" width="100" />
            <ElTableColumn label="次数" width="80" align="right">
              <template #default="{ row }">{{ fmtCount(row.totalCount) }}</template>
            </ElTableColumn>
            <ElTableColumn label="失败" width="80" align="right">
              <template #default="{ row }">{{ fmtCount(row.failCount) }}</template>
            </ElTableColumn>
            <ElTableColumn label="失败率" width="90" align="right">
              <template #default="{ row }">{{ fmtRate(row.failRate) }}</template>
            </ElTableColumn>
            <ElTableColumn label="平均耗时" width="100" align="right">
              <template #default="{ row }">{{ fmtMs(row.avgDurationMs) }}</template>
            </ElTableColumn>
            <ElTableColumn label="P95" width="90" align="right">
              <template #default="{ row }">{{ fmtPercentile(row.p95DurationMs, row.percentileApproximate) }}</template>
            </ElTableColumn>
          </ElTable>
        </div>
      </ElCard>
    </section>

    <ElCard class="art-table-card metrics-hotspot-card" shadow="never" data-testid="metrics-decision-rules">
      <div class="metrics-section-heading">
        <h2>规则命中与结果分布</h2>
        <span>按流程版本与规则编号统计</span>
      </div>
      <ElAlert v-if="decisionRulesError" :title="decisionRulesError" type="error" :closable="false" role="alert" />
      <div class="metrics-table-wrap">
        <ElTable :data="decisionRuleMetrics" :row-key="decisionRuleRowKey" :loading="decisionRulesLoading" stripe class="metrics-table">
          <ElTableColumn prop="chainCode" label="资产编码" min-width="150" show-overflow-tooltip />
          <ElTableColumn prop="chainVersion" label="版本" width="85" />
          <ElTableColumn prop="nodeName" label="决策表" min-width="140" show-overflow-tooltip />
          <ElTableColumn prop="ruleId" label="规则编号" min-width="150" show-overflow-tooltip />
          <ElTableColumn prop="resultCode" label="结果码" min-width="120" show-overflow-tooltip />
          <ElTableColumn prop="hitPolicy" label="策略" width="120" />
          <ElTableColumn label="评估次数" width="100" align="right"><template #default="{ row }">{{ fmtCount(row.evaluationCount) }}</template></ElTableColumn>
          <ElTableColumn label="条件命中" width="100" align="right"><template #default="{ row }">{{ fmtCount(row.matchedCount) }}</template></ElTableColumn>
          <ElTableColumn label="选中次数" width="100" align="right"><template #default="{ row }">{{ fmtCount(row.selectedCount) }}</template></ElTableColumn>
          <ElTableColumn label="命中率" width="100" align="right"><template #default="{ row }">{{ fmtRate(row.hitRate) }}</template></ElTableColumn>
        </ElTable>
      </div>
    </ElCard>
  </div>
</template>

<script setup lang="ts">
  import { useMediaQuery } from '@vueuse/core'
  import type { LineDataItem } from '@/types/component/chart'
  import type { YcDecisionRuleMetricVO, YcMetricsNodeTopVO, YcMetricsQueryDTO } from '@/api/engine/metrics'
  import { useMetricsWorkspace } from './use-metrics-workspace'
  const isMobile = useMediaQuery('(max-width: 767px)')

  defineOptions({ name: 'YcMetrics' })

  const nodeRowKey = (row: YcMetricsNodeTopVO) => JSON.stringify([row.chainCode, row.nodeId])
  const decisionRuleRowKey = (row: YcDecisionRuleMetricVO) => JSON.stringify([row.chainCode, row.chainVersion, row.nodeId, row.ruleId, row.resultCode])

  interface SearchForm {
    preset: string
    startTime: string
    endTime: string
    chainName?: string
    executeMode?: string
    environmentCode?: 'development' | 'test' | 'production'
    orderBy: 'fail' | 'avgDuration'
  }

  const searchForm = ref<SearchForm>({
    preset: '24h',
    startTime: '',
    endTime: '',
    chainName: undefined,
    executeMode: undefined,
    environmentCode: undefined,
    orderBy: 'fail'
  })
  let appliedQuery: YcMetricsQueryDTO | null = null
  const customRange = ref<[string, string] | null>(null)
  const customRangeValid = computed(() => {
    const range = customRange.value
    if (!range || range.length !== 2 || !range[0] || !range[1]) return false
    const start = new Date(range[0].replace(' ', 'T')).getTime()
    const end = new Date(range[1].replace(' ', 'T')).getTime()
    return Number.isFinite(start) && Number.isFinite(end) && end > start
  })
  const {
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
    loadAll: loadMetrics,
    loadNodeTop: loadMetricsNodeTop
  } = useMetricsWorkspace()

  const primaryOverviewCards = computed(() => {
    const o = overview.value
    return [
      { label: '调用量', value: fmtCount(o?.totalCount) },
      { label: '成功率', value: fmtRate(o?.successRate) },
      { label: '平均耗时', value: fmtMs(o?.avgDurationMs) },
      { label: '运行中', value: fmtCount(o?.runningCount) }
    ]
  })

  const overviewSummary = computed(() => {
    const o = overview.value
    return [
      { label: '成功', value: fmtCount(o?.successCount) },
      { label: '失败', value: fmtCount(o?.failCount) },
      { label: 'P50', value: fmtPercentile(o?.p50DurationMs, o?.percentileApproximate) },
      { label: 'P95', value: fmtPercentile(o?.p95DurationMs, o?.percentileApproximate) },
      { label: 'P99', value: fmtPercentile(o?.p99DurationMs, o?.percentileApproximate) }
    ]
  })

  const trendXAxis = computed(() => trendList.value.map((p) => p.bucketStart))
  const trendCountData = computed<LineDataItem[]>(() => [
    { name: '调用量', data: trendList.value.map((p) => p.totalCount ?? 0) }
  ])
  const trendRateData = computed<LineDataItem[]>(() => [
    { name: '成功率 (%)', data: trendList.value.map((p) => p.successRate) }
  ])

  function fmtCount(v: number | null | undefined): string {
    if (v === null || v === undefined) return '-'
    return Math.round(v).toLocaleString('en-US')
  }

  function fmtRate(v: number | null | undefined): string {
    if (v === null || v === undefined) return '-'
    return v.toFixed(1) + '%'
  }

  function fmtMs(v: number | null | undefined): string {
    if (v === null || v === undefined) return '-'
    return Math.round(v) + ' ms'
  }

  function fmtPercentile(v: number | null | undefined, approximate?: boolean): string {
    return v === null || v === undefined ? '-' : `${approximate && v > 1000 ? '≈ ' : ''}${fmtMs(v)}`
  }

  function applyPreset(preset: string) {
    const now = new Date()
    const hours: Record<string, number> = { '1h': 1, '24h': 24, '7d': 7 * 24, '30d': 30 * 24 }
    searchForm.value.startTime = new Date(now.getTime() - (hours[preset] ?? 0) * 3600_000).toISOString()
    searchForm.value.endTime = now.toISOString()
  }

  function onPresetChange(v: string | number | boolean | undefined) {
    if (v === undefined) return
    searchForm.value.preset = String(v)
    if (v === 'custom') {
      customRange.value = null
      searchForm.value.startTime = ''
      searchForm.value.endTime = ''
      return
    }
    loadAll()
  }

  function onCustomChange(v: [string, string] | null) {
    customRange.value = v
    searchForm.value.startTime = v?.[0] ?? ''
    searchForm.value.endTime = v?.[1] ?? ''
    if (customRangeValid.value) loadAll()
  }

  function buildQuery(): YcMetricsQueryDTO {
    return {
      startTime: new Date(searchForm.value.startTime.replace(' ', 'T')).toISOString(),
      endTime: new Date(searchForm.value.endTime.replace(' ', 'T')).toISOString(),
      chainName: searchForm.value.chainName,
      executeMode: searchForm.value.executeMode,
      environmentCode: searchForm.value.environmentCode,
      orderBy: searchForm.value.orderBy
    }
  }

  async function loadAll() {
    if (searchForm.value.preset === 'custom') {
      if (!customRangeValid.value) return
      searchForm.value.startTime = customRange.value![0]
      searchForm.value.endTime = customRange.value![1]
    } else {
      applyPreset(searchForm.value.preset)
    }
    const query = buildQuery()
    appliedQuery = query
    await loadMetrics(query)
  }

  async function loadNodeTop() {
    if (searchForm.value.preset === 'custom' && !customRangeValid.value) return
    await loadMetricsNodeTop({ ...(appliedQuery ?? buildQuery()), orderBy: searchForm.value.orderBy })
  }

  function resetSearch() {
    searchForm.value.preset = '24h'
    searchForm.value.chainName = undefined
    searchForm.value.executeMode = undefined
    searchForm.value.environmentCode = undefined
    searchForm.value.orderBy = 'fail'
    customRange.value = null
    loadAll()
  }

  onMounted(() => {
    loadAll()
  })
</script>

<style scoped>
  .metrics-page {
    display: flex;
    flex-direction: column;
    gap: 12px;
  }

  .metrics-filter-card > :deep(.el-card__body),
  .metrics-chart-card > :deep(.el-card__body),
  .metrics-hotspot-card > :deep(.el-card__body) {
    padding: 12px;
  }

  .metrics-filter :deep(.el-form-item) {
    margin-bottom: 8px;
  }

  .metrics-filter :deep(.el-radio-group) {
    display: flex;
    flex-wrap: wrap;
  }

  .metrics-filter :deep(.el-radio-button__inner),
  .metrics-filter :deep(.el-button) {
    min-height: 40px;
  }

  .metrics-kpi-grid,
  .metrics-chart-grid,
  .metrics-hotspot-grid {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 12px;
  }

  .metrics-kpi-grid {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }

  .metrics-kpi,
  .metrics-summary__item {
    min-width: 0;
    border: 1px solid var(--yc-color-border);
    border-radius: var(--yc-radius-panel);
    background: var(--yc-color-surface);
  }

  .metrics-kpi {
    display: flex;
    min-height: 88px;
    flex-direction: column;
    justify-content: center;
    padding: 12px 16px;
  }

  .metrics-kpi__label,
  .metrics-summary__item span {
    color: var(--yc-color-text-muted);
    font-size: 12px;
  }

  .metrics-kpi__value {
    margin-top: 6px;
    color: var(--yc-color-text);
    font-size: 22px;
    font-weight: 700;
    line-height: 1.1;
  }

  .metrics-summary {
    display: grid;
    grid-template-columns: repeat(5, minmax(0, 1fr));
    gap: 8px;
  }

  .metrics-summary__item {
    display: flex;
    min-height: 56px;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
    padding: 10px 12px;
  }

  .metrics-summary__item strong {
    color: var(--yc-color-text-secondary);
    font-size: 14px;
  }

  .metrics-section-heading {
    display: flex;
    min-height: 28px;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    margin-bottom: 10px;
  }

  .metrics-section-heading h2 {
    margin: 0;
    color: var(--yc-color-text);
    font-size: 15px;
    font-weight: 700;
  }

  .metrics-section-heading > span {
    color: var(--yc-color-text-muted);
    font-size: 12px;
  }

  .metrics-table-wrap {
    min-width: 0;
    overflow-x: auto;
  }

  .metrics-table {
    min-width: 620px;
  }

  .metrics-hotspot-card :deep(.el-radio-button__inner) {
    padding: 6px 9px;
    font-size: 12px;
  }

  @media (max-width: 1199px) {
    .metrics-chart-grid,
    .metrics-hotspot-grid {
      grid-template-columns: 1fr;
    }
  }

  @media (max-width: 767px) {
    .metrics-page {
      gap: 8px;
    }

    .metrics-filter :deep(.el-form-item),
    .metrics-filter :deep(.el-form-item__content),
    .metrics-filter :deep(.el-input),
    .metrics-filter :deep(.el-select),
    .metrics-filter :deep(.el-date-editor) {
      width: 100%;
      margin-right: 0;
    }

    .metrics-filter :deep(.el-radio-button__inner),
    .metrics-filter :deep(.el-input__wrapper),
    .metrics-filter :deep(.el-select__wrapper),
    .metrics-filter :deep(.el-button) {
      min-height: 44px;
    }

    .metrics-kpi-grid {
      grid-template-columns: repeat(2, minmax(0, 1fr));
      gap: 8px;
    }

    .metrics-kpi {
      min-height: 76px;
      padding: 10px 12px;
    }

    .metrics-kpi__value {
      font-size: 18px;
    }

    .metrics-summary {
      grid-template-columns: repeat(2, minmax(0, 1fr));
    }

    .metrics-summary__item {
      min-height: 48px;
      padding: 8px 10px;
    }

    .metrics-section-heading {
      align-items: flex-start;
      flex-direction: column;
      gap: 6px;
    }
  }
</style>
