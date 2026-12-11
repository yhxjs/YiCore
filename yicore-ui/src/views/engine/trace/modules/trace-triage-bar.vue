<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <section class="triage-bar" aria-labelledby="trace-workspace-title">
    <header class="triage-heading">
      <div class="title-group">
        <h1 id="trace-workspace-title">执行轨迹</h1>
        <span class="scope-label">{{ presetLabel }}</span>
      </div>
      <div class="heading-actions">
        <ElTooltip content="刷新当前数据" placement="bottom">
          <ElButton
            class="icon-action"
            :loading="refreshing"
            aria-label="刷新当前数据"
            @click="emit('refresh')"
          >
            <ElIcon v-if="!refreshing"><Refresh /></ElIcon>
          </ElButton>
        </ElTooltip>
        <ElButton
          class="filter-action"
          :type="searchExpanded ? 'primary' : 'default'"
          :plain="searchExpanded"
          :aria-expanded="searchExpanded"
          aria-controls="trace-advanced-search"
          @click="emit('update:searchExpanded', !searchExpanded)"
        >
          <ElIcon><Filter /></ElIcon>
          更多筛选
        </ElButton>
      </div>
    </header>

    <div
      class="segment-list"
      role="group"
      aria-label="轨迹分类"
      :aria-busy="summaryLoading"
    >
      <button
        v-for="segment in segments"
        :key="segment.key"
        type="button"
        class="segment-button"
        :class="{ 'is-active': activeSegment === segment.key }"
        :aria-pressed="activeSegment === segment.key"
        @click="emit('update:activeSegment', segment.key)"
      >
        <span class="segment-copy">
          <span class="segment-label">{{ segment.label }}</span>
          <span v-if="segment.key === 'slow'" class="segment-threshold">
            &gt;= {{ summary?.slowThresholdMs ?? '--' }}ms
          </span>
        </span>
        <span class="segment-count" :class="{ 'is-loading': summaryLoading }">
          {{ countFor(segment.key) }}
        </span>
      </button>
    </div>

    <footer class="triage-footer">
      <div class="preset-list" role="group" aria-label="时间范围">
        <button
          v-for="preset in presets"
          :key="preset.key"
          type="button"
          class="preset-button"
          :aria-pressed="timePreset === preset.key"
          @click="selectPreset(preset.key)"
        >
          {{ preset.label }}
        </button>
      </div>
      <div v-if="summaryError" class="summary-error" role="status">
        <span>分类计数暂不可用</span>
        <ElButton link type="primary" @click="emit('retrySummary')">重试</ElButton>
      </div>
    </footer>
  </section>
</template>

<script setup lang="ts">
  import { computed } from 'vue'
  import { Filter, Refresh } from '@element-plus/icons-vue'
  import { ElButton, ElIcon, ElTooltip } from 'element-plus'
  import type { YcTraceSummaryVO } from '@/api/engine/trace'
  import type {
    TraceSegment,
    TraceTimePreset
  } from './trace-workspace'

  defineOptions({ name: 'TraceTriageBar' })

  interface Props {
    activeSegment: TraceSegment
    summary: YcTraceSummaryVO | null
    summaryLoading: boolean
    summaryError: string | null
    timePreset: TraceTimePreset
    searchExpanded: boolean
    refreshing?: boolean
  }

  interface Emits {
    (event: 'update:activeSegment', value: TraceSegment): void
    (event: 'update:timePreset', value: TraceTimePreset): void
    (event: 'update:searchExpanded', value: boolean): void
    (event: 'retrySummary'): void
    (event: 'refresh'): void
  }

  const props = withDefaults(defineProps<Props>(), {
    refreshing: false
  })
  const emit = defineEmits<Emits>()

  const segments: Array<{ key: TraceSegment; label: string }> = [
    { key: 'attention', label: '需关注' },
    { key: 'all', label: '全部' },
    { key: 'failed', label: '失败' },
    { key: 'slow', label: '慢调用' },
    { key: 'abnormal', label: '轨迹异常' }
  ]

  const presets: Array<{ key: TraceTimePreset; label: string }> = [
    { key: 'lastHour', label: '最近一小时' },
    { key: 'today', label: '今天' },
    { key: 'custom', label: '自定义' }
  ]

  const presetLabel = computed(() =>
    presets.find(item => item.key === props.timePreset)?.label ?? '自定义'
  )

  const countFor = (segment: TraceSegment) => {
    if (props.summaryLoading || props.summaryError || !props.summary) return '--'
    if (segment === 'attention') return props.summary.attentionCount
    if (segment === 'failed') return props.summary.failedCount
    if (segment === 'slow') return props.summary.slowCount
    if (segment === 'abnormal') return props.summary.abnormalCount
    return props.summary.totalCount
  }

  const selectPreset = (preset: TraceTimePreset) => {
    emit('update:timePreset', preset)
    if (preset === 'custom') {
      emit('update:searchExpanded', true)
    }
  }
</script>

<style scoped>
  .triage-bar {
    border: 1px solid var(--yc-color-border);
    border-radius: var(--yc-radius-panel);
    background: var(--yc-color-surface);
  }

  .triage-heading,
  .triage-footer,
  .heading-actions,
  .title-group,
  .preset-list {
    display: flex;
    align-items: center;
  }

  .triage-heading {
    min-height: 56px;
    padding: 8px 12px 8px 16px;
    justify-content: space-between;
    gap: 12px;
    border-bottom: 1px solid var(--yc-color-border);
  }

  .title-group {
    min-width: 0;
    gap: 10px;
  }

  .title-group h1 {
    margin: 0;
    font-size: 18px;
    line-height: 24px;
    font-weight: 650;
    letter-spacing: 0;
  }

  .scope-label {
    color: var(--yc-color-text-muted);
    font-size: 12px;
    white-space: nowrap;
  }

  .heading-actions {
    gap: 8px;
  }

  .icon-action.el-button {
    width: 36px;
    height: 36px;
    padding: 0;
  }

  .filter-action.el-button {
    height: 36px;
    margin: 0;
  }

  .segment-list {
    display: grid;
    grid-template-columns: repeat(5, minmax(0, 1fr));
  }

  .segment-button {
    min-width: 0;
    min-height: 64px;
    padding: 9px 14px;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
    border: 0;
    border-right: 1px solid var(--yc-color-border);
    background: transparent;
    color: var(--yc-color-text-secondary);
    cursor: pointer;
    transition:
      color var(--yc-duration-fast) var(--yc-ease-out),
      background-color var(--yc-duration-fast) var(--yc-ease-out),
      box-shadow var(--yc-duration-fast) var(--yc-ease-out);
  }

  .segment-button:last-child {
    border-right: 0;
  }

  .segment-button:hover {
    background: var(--yc-color-sidebar);
    color: var(--yc-color-text);
  }

  .segment-button.is-active {
    background: var(--yc-color-primary-soft);
    color: var(--yc-color-primary-hover);
    box-shadow: inset 0 -2px 0 var(--yc-color-primary);
  }

  .segment-copy {
    min-width: 0;
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 2px;
  }

  .segment-label {
    font-size: 13px;
    line-height: 18px;
    font-weight: 600;
    white-space: nowrap;
  }

  .segment-threshold {
    color: var(--yc-color-text-muted);
    font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
    font-size: 11px;
    white-space: nowrap;
  }

  .segment-count {
    min-width: 28px;
    font-size: 20px;
    line-height: 24px;
    font-variant-numeric: tabular-nums;
    font-weight: 650;
    text-align: right;
  }

  .segment-count.is-loading {
    color: var(--yc-color-text-muted);
    animation: count-pulse 1s ease-in-out infinite alternate;
  }

  .triage-footer {
    min-height: 48px;
    padding: 6px 12px;
    justify-content: space-between;
    gap: 12px;
    border-top: 1px solid var(--yc-color-border);
  }

  .preset-list {
    min-width: 0;
    gap: 2px;
    padding: 2px;
    border: 1px solid var(--yc-color-border);
    border-radius: var(--yc-radius-control);
    background: var(--yc-color-sidebar);
  }

  .preset-button {
    min-height: 30px;
    padding: 4px 10px;
    border: 0;
    border-radius: 3px;
    background: transparent;
    color: var(--yc-color-text-secondary);
    font-size: 12px;
    cursor: pointer;
  }

  .preset-button:hover {
    color: var(--yc-color-text);
  }

  .preset-button[aria-pressed='true'] {
    background: var(--yc-color-surface);
    color: var(--yc-color-primary-hover);
    box-shadow: 0 1px 2px rgb(23 32 51 / 10%);
  }

  .summary-error {
    display: flex;
    align-items: center;
    gap: 4px;
    color: var(--yc-color-danger);
    font-size: 12px;
  }

  @keyframes count-pulse {
    from { opacity: 0.45; }
    to { opacity: 1; }
  }

  @media (max-width: 767px) {
    .triage-heading {
      min-height: 52px;
      padding-left: 12px;
    }

    .scope-label,
    .filter-action :deep(.el-icon) {
      display: none;
    }

    .filter-action.el-button,
    .icon-action.el-button {
      min-height: 44px;
    }

    .segment-list {
      grid-template-columns: repeat(5, minmax(92px, 1fr));
      overflow-x: auto;
      overscroll-behavior-inline: contain;
    }

    .segment-button {
      min-height: 60px;
      padding: 8px 10px;
    }

    .segment-count {
      font-size: 17px;
    }

    .triage-footer {
      align-items: stretch;
      flex-direction: column;
      padding: 8px;
    }

    .preset-list {
      width: 100%;
    }

    .preset-button {
      min-height: 44px;
      flex: 1;
      padding-inline: 4px;
    }
  }

  @media (max-width: 390px) {
    .segment-list {
      grid-template-columns: repeat(5, minmax(0, 1fr));
      overflow-x: visible;
    }

    .segment-button {
      min-height: 64px;
      padding: 6px 2px;
      flex-direction: column;
      justify-content: center;
      gap: 1px;
    }

    .segment-copy {
      align-items: center;
      gap: 0;
    }

    .segment-label {
      font-size: 12px;
      line-height: 16px;
    }

    .segment-threshold {
      font-size: 11px;
      line-height: 12px;
    }

    .segment-count {
      min-width: 0;
      font-size: 15px;
      line-height: 18px;
      text-align: center;
    }
  }
</style>
