<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <section class="trace-inbox" data-testid="trace-inbox" aria-labelledby="trace-inbox-title">
    <header class="inbox-header">
      <h2 id="trace-inbox-title">{{ title }}</h2>
      <span class="inbox-total">{{ total }} 条</span>
    </header>

    <div v-if="loading" class="inbox-body inbox-skeleton" aria-label="正在加载轨迹">
      <div v-for="index in 6" :key="index" class="skeleton-row">
        <span class="skeleton-status" />
        <span class="skeleton-main" />
        <span class="skeleton-meta" />
      </div>
    </div>

    <div v-else-if="error" class="inbox-state" role="alert">
      <WarningFilled class="state-icon state-icon-danger" />
      <strong>轨迹列表加载失败</strong>
      <span>{{ error }}</span>
      <ElButton type="primary" plain @click="emit('retry')">重新加载</ElButton>
    </div>

    <div v-else-if="rows.length === 0" class="inbox-state" data-testid="trace-empty-list">
      <DocumentRemove class="state-icon" />
      <strong>{{ emptyMessage }}</strong>
      <span>{{ emptyHint }}</span>
    </div>

    <div v-else class="inbox-body" role="list" :aria-label="listLabel">
      <article v-for="row in rows" :key="row.traceId || String(row.id)" role="listitem">
        <button
          type="button"
          class="trace-row"
          :class="rowClass(row)"
          :data-trace-id="row.traceId || undefined"
          data-testid="trace-row"
          :aria-current="row.traceId === selectedTraceId ? 'true' : undefined"
          :disabled="!row.traceId"
          @click="emit('select', row)"
        >
          <span class="row-status">
            <ElIcon :class="`status-${statusMeta(row).tone}`">
              <component :is="statusIcon(row)" />
            </ElIcon>
            <span>{{ statusMeta(row).label }}</span>
          </span>
          <span class="row-primary">
            <strong class="chain-name">{{ row.chainName || '未命名规则链' }}</strong>
            <span class="trace-id">{{ row.traceId || '-' }}</span>
          </span>
          <span class="row-badges">
            <span v-if="row.success === 0" class="risk-badge risk-danger">失败</span>
            <span v-if="isAbnormal(row)" class="risk-badge risk-warning">轨迹异常</span>
            <span v-if="isSlow(row)" class="risk-badge risk-slow">慢调用</span>
          </span>
          <span class="row-time">{{ row.startTime || '-' }}</span>
          <span class="row-duration">
            {{ row.durationMs != null ? `${row.durationMs} ms` : '-' }}
          </span>
        </button>
      </article>
    </div>

    <footer v-if="!loading && !error && total > 0" class="inbox-pagination">
      <ElPagination
        size="small"
        background
        :layout="paginationLayout"
        :current-page="currentPage"
        :page-size="pageSize"
        :total="total"
        @current-change="emit('update:currentPage', $event)"
      >
        <ElSelect
          v-if="!isMobile"
          :model-value="pageSize"
          size="small"
          aria-label="每页轨迹条数"
          placeholder="每页条数"
          style="width: 112px"
          @change="emit('update:pageSize', $event)"
        >
          <ElOption v-for="size in [10, 20, 50]" :key="size" :label="`${size} 条/页`" :value="size" />
        </ElSelect>
      </ElPagination>
    </footer>
  </section>
</template>

<script setup lang="ts">
  import { computed, type Component } from 'vue'
  import {
    CircleCloseFilled,
    Clock,
    DocumentRemove,
    QuestionFilled,
    SuccessFilled,
    WarningFilled
  } from '@element-plus/icons-vue'
  import { ElButton, ElIcon, ElOption, ElPagination, ElSelect } from 'element-plus'
  import { useMediaQuery } from '@vueuse/core'
  import type { YcExecLogVO } from '@/api/engine/trace'
  import {
    formatTraceStatus,
    type TraceStatusTone
  } from './trace-workspace'

  defineOptions({ name: 'TraceInbox' })

  interface Props {
    rows: YcExecLogVO[]
    selectedTraceId: string | null
    loading: boolean
    error: string | null
    currentPage: number
    pageSize: number
    total: number
    emptyMessage: string
    slowThresholdMs: number
    title?: string
    emptyHint?: string
    listLabel?: string
  }

  interface Emits {
    (event: 'select', value: YcExecLogVO): void
    (event: 'retry'): void
    (event: 'update:pageSize', value: number): void
    (event: 'update:currentPage', value: number): void
  }

  const props = withDefaults(defineProps<Props>(), {
    title: '轨迹列表',
    emptyHint: '可调整分类或时间范围后重试',
    listLabel: '执行轨迹'
  })
  const emit = defineEmits<Emits>()
  const isMobile = useMediaQuery('(max-width: 767px)')
  const paginationLayout = computed(() =>
    isMobile.value ? 'prev, pager, next' : 'total, slot, prev, pager, next'
  )

  const icons: Record<TraceStatusTone, Component> = {
    primary: Clock,
    success: SuccessFilled,
    warning: WarningFilled,
    danger: CircleCloseFilled,
    info: QuestionFilled
  }

  const statusMeta = (row: YcExecLogVO) => formatTraceStatus(row)
  const statusIcon = (row: YcExecLogVO) => icons[statusMeta(row).tone]
  const isAbnormal = (row: YcExecLogVO) =>
    row.traceStatus === 'INCOMPLETE' || row.traceStatus === 'UNKNOWN'
  const isSlow = (row: YcExecLogVO) =>
    row.durationMs != null && row.durationMs >= props.slowThresholdMs

  const rowClass = (row: YcExecLogVO) => ({
    'is-selected': row.traceId === props.selectedTraceId,
    'is-failed': row.success === 0,
    'is-abnormal': row.success !== 0 && isAbnormal(row),
    'is-slow': row.success !== 0 && !isAbnormal(row) && isSlow(row)
  })
</script>

<style scoped>
  .trace-inbox {
    min-width: 0;
    display: flex;
    flex-direction: column;
    border: 1px solid var(--yc-color-border);
    border-radius: var(--yc-radius-panel);
    background: var(--yc-color-surface);
    overflow: hidden;
  }

  .inbox-header {
    min-height: 44px;
    padding: 8px 12px;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    border-bottom: 1px solid var(--yc-color-border);
    background: var(--yc-color-sidebar);
  }

  .inbox-header h2 {
    margin: 0;
    font-size: 14px;
    line-height: 20px;
    font-weight: 650;
    letter-spacing: 0;
  }

  .inbox-total {
    color: var(--yc-color-text-muted);
    font-size: 12px;
    font-variant-numeric: tabular-nums;
  }

  .inbox-body {
    min-height: 0;
    flex: 1;
    overflow-y: auto;
  }

  .inbox-body article + article {
    border-top: 1px solid var(--yc-color-border);
  }

  .trace-row {
    width: 100%;
    min-height: 82px;
    padding: 10px 12px;
    display: grid;
    grid-template-columns: minmax(112px, auto) minmax(0, 1fr) auto;
    grid-template-areas:
      'status primary duration'
      'badges primary time';
    align-items: center;
    gap: 5px 12px;
    border: 0;
    background: transparent;
    color: var(--yc-color-text);
    text-align: left;
    cursor: pointer;
    transition:
      background-color var(--yc-duration-fast) var(--yc-ease-out),
      box-shadow var(--yc-duration-fast) var(--yc-ease-out);
  }

  .trace-row:hover {
    background: var(--yc-color-sidebar);
  }

  .trace-row.is-selected {
    background: var(--yc-color-primary-soft);
    box-shadow: inset 2px 0 0 var(--yc-color-primary);
  }

  .trace-row.is-failed:not(.is-selected) {
    background: color-mix(in srgb, var(--yc-color-danger) 6%, white);
  }

  .trace-row.is-abnormal:not(.is-selected),
  .trace-row.is-slow:not(.is-selected) {
    background: color-mix(in srgb, var(--yc-color-warning) 5%, white);
  }

  .trace-row:disabled {
    cursor: not-allowed;
    opacity: 0.65;
  }

  .row-status,
  .row-badges {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
  }

  .row-status {
    grid-area: status;
    gap: 6px;
    font-size: 12px;
    font-weight: 600;
    white-space: nowrap;
  }

  .row-primary {
    grid-area: primary;
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 5px;
  }

  .chain-name,
  .trace-id {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .chain-name {
    font-size: 14px;
    line-height: 20px;
  }

  .trace-id {
    color: var(--yc-color-text-muted);
    font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
    font-size: 11px;
  }

  .row-badges {
    grid-area: badges;
    gap: 4px;
  }

  .risk-badge {
    min-height: 20px;
    padding: 1px 5px;
    border: 1px solid currentColor;
    border-radius: 3px;
    font-size: 11px;
    line-height: 16px;
  }

  .risk-danger { color: var(--yc-color-danger); }
  .risk-warning,
  .risk-slow { color: var(--yc-color-warning); }

  .row-time,
  .row-duration {
    color: var(--yc-color-text-muted);
    font-size: 11px;
    font-variant-numeric: tabular-nums;
    text-align: right;
    white-space: nowrap;
  }

  .row-time { grid-area: time; }
  .row-duration {
    grid-area: duration;
    color: var(--yc-color-text-secondary);
    font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
    font-size: 12px;
    font-weight: 600;
  }

  .status-primary { color: var(--yc-color-primary); }
  .status-success { color: var(--yc-color-success); }
  .status-warning { color: var(--yc-color-warning); }
  .status-danger { color: var(--yc-color-danger); }
  .status-info { color: var(--yc-color-text-muted); }

  .inbox-pagination {
    min-height: 52px;
    padding: 8px 10px;
    display: flex;
    align-items: center;
    justify-content: flex-end;
    border-top: 1px solid var(--yc-color-border);
    background: var(--yc-color-sidebar);
  }

  .inbox-state {
    min-height: 240px;
    padding: 24px;
    display: flex;
    align-items: center;
    justify-content: center;
    flex-direction: column;
    gap: 8px;
    color: var(--yc-color-text-muted);
    text-align: center;
  }

  .inbox-state strong {
    color: var(--yc-color-text);
    font-size: 14px;
  }

  .state-icon {
    width: 28px;
    color: var(--yc-color-text-muted);
  }

  .state-icon-danger {
    color: var(--yc-color-danger);
  }

  .skeleton-row {
    min-height: 82px;
    padding: 12px;
    display: grid;
    grid-template-columns: 92px minmax(0, 1fr) 72px;
    gap: 12px;
    align-items: center;
    border-bottom: 1px solid var(--yc-color-border);
  }

  .skeleton-row span {
    display: block;
    height: 12px;
    border-radius: 2px;
    background: var(--el-fill-color);
    animation: skeleton-pulse 900ms ease-in-out infinite alternate;
  }

  .skeleton-main { width: 72%; }
  .skeleton-meta { width: 100%; }

  @keyframes skeleton-pulse {
    from { opacity: 0.5; }
    to { opacity: 1; }
  }

  @media (max-width: 767px) {
    .trace-row {
      min-height: 94px;
      padding: 10px;
      grid-template-columns: minmax(0, 1fr) auto;
      grid-template-areas:
        'primary duration'
        'status time'
        'badges badges';
      gap: 5px 8px;
    }

    .trace-row.is-selected {
      box-shadow: inset 0 0 0 2px var(--yc-color-primary);
    }

    .row-status {
      min-height: 24px;
    }

    .inbox-pagination {
      min-height: 60px;
      justify-content: center;
      overflow: hidden;
    }

    .inbox-pagination :deep(.btn-prev),
    .inbox-pagination :deep(.btn-next),
    .inbox-pagination :deep(.el-pager li) {
      min-width: 44px;
      min-height: 44px;
    }
  }
</style>
