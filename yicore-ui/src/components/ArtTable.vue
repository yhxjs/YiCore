<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div class="art-table">
    <div v-if="error" class="art-table__error" role="alert">
      <ElIcon class="art-table__error-icon" aria-hidden="true">
        <WarningFilled />
      </ElIcon>
      <div class="art-table__error-copy">
        <strong>列表加载失败</strong>
        <span>{{ error }}</span>
      </div>
      <ElButton type="primary" plain @click="emit('retry')">重新加载</ElButton>
    </div>

    <ElTable
      v-if="!isMobile"
      v-loading="!!loading"
      :data="tableData"
      :row-key="rowKey"
      v-bind="$attrs"
      class="art-table__desktop"
      :empty-text="error ? '' : emptyText"
      @expand-change="(row, rows) => emit('expand-change', row, Array.isArray(rows) ? rows : [])"
    >
      <template v-for="column in visibleColumns" :key="column.prop || column.type || column.label">
        <ElTableColumn
          v-if="column.type === 'selection' || column.type === 'index'"
          v-bind="cleanCol(column)"
        />
        <ElTableColumn v-else v-bind="cleanCol(column)">
          <template #default="scope">
            <component v-if="scope.$index >= 0" :is="() => renderCell(column, scope.row, scope.$index)" />
          </template>
        </ElTableColumn>
      </template>
      <slot />
    </ElTable>

    <div
      v-else
      v-loading="!!loading"
      data-testid="mobile-table-list"
      class="art-table__mobile"
      role="list"
      aria-label="数据列表"
    >
      <ElEmpty v-if="!error && !tableData.length" :description="emptyText" />
      <article
        v-for="({ row, parents }, index) in mobileRows"
        v-else
        :key="rowIdentity(row, index)"
        class="art-table__mobile-card"
        role="listitem"
      >
        <p v-if="parents.length" class="art-table__mobile-path">{{ parents.join(' / ') }}</p>
        <div
          v-if="mobileTitleColumn || mobileBadgeColumns.length"
          class="art-table__mobile-heading"
        >
          <div v-if="mobileTitleColumn" class="art-table__mobile-title">
            <component :is="() => renderOptionalCell(mobileTitleColumn, row, index)" />
          </div>
          <div v-if="mobileBadgeColumns.length" class="art-table__mobile-badges">
            <div
              v-for="column in mobileBadgeColumns"
              :key="column.prop || column.label"
              class="art-table__mobile-badge"
            >
              <component :is="() => renderCell(column, row, index)" />
            </div>
          </div>
        </div>
        <div v-if="mobileSummaryColumns.length" class="art-table__mobile-summaries">
          <div
            v-for="column in mobileSummaryColumns"
            :key="column.prop || column.label"
            class="art-table__mobile-summary"
          >
            <component :is="() => renderCell(column, row, index)" />
          </div>
        </div>
        <dl v-if="mobileDetailColumns.length" class="art-table__mobile-details">
          <div
            v-for="column in mobileDetailColumns"
            :key="column.prop || column.label"
            class="art-table__mobile-field"
          >
            <dt>{{ column.label }}</dt>
            <dd><component :is="() => renderCell(column, row, index)" /></dd>
          </div>
        </dl>
        <div v-if="mobileOperationColumn" class="art-table__mobile-actions">
          <component :is="() => renderOptionalCell(mobileOperationColumn, row, index)" />
        </div>
        <details v-for="column in mobileExpandColumns" :key="column.slotName" class="art-table__mobile-expand" @toggle="toggleExpanded($event, row, index)">
          <summary>{{ column.label || '查看详情' }}</summary>
          <component :is="() => renderCell(column, row, index)" />
        </details>
      </article>
    </div>

    <div v-if="pagination" class="art-table__pagination">
      <ElPagination
        background
        :layout="isMobile ? 'prev, slot, next' : 'total, prev, pager, next, slot, jumper'"
        :total="pagination.total || 0"
        :page-size="pagination.size || 10"
        :current-page="pagination.current || 1"
        :disabled="!!loading"
        @current-change="(current: number) => emit('pagination:current-change', current)"
      >
        <span v-if="isMobile" class="art-table__page-status" role="status">
          {{ pagination.current || 1 }} / {{ Math.max(1, Math.ceil((pagination.total || 0) / (pagination.size || 10))) }} 页
        </span>
        <ElSelect
          v-else
          class="art-table__page-size"
          aria-label="每页条数"
          placeholder="选择每页条数"
          :model-value="pagination.size || 10"
          :disabled="!!loading"
          @change="(size: number) => emit('pagination:size-change', size)"
        >
          <ElOption v-for="size in [10, 20, 30, 50, 100]" :key="size" :value="size" :label="`${size} 条/页`" />
        </ElSelect>
      </ElPagination>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, useSlots } from 'vue'
import { useMediaQuery } from '@vueuse/core'
import { WarningFilled } from '@element-plus/icons-vue'
import type { TableColumn } from '@/types/common/ui'

defineOptions({ name: 'ArtTable', inheritAttrs: false })

interface Pagination {
  current?: number
  size?: number
  total?: number
}

const props = withDefaults(
  defineProps<{
    loading?: boolean
    data?: unknown[]
    columns?: TableColumn[]
    pagination?: Pagination
    error?: string | null
    emptyText?: string
    rowKey?: string
  }>(),
  {
    data: () => [],
    columns: () => [],
    error: null,
    emptyText: '暂无数据'
  }
)

const emit = defineEmits<{
  (e: 'pagination:size-change', size: number): void
  (e: 'pagination:current-change', current: number): void
  (e: 'retry'): void
  (e: 'expand-change', row: object, rows: object[]): void
}>()

const slots = useSlots()
const isMobile = useMediaQuery('(max-width: 767px)')
const isTableRow = (value: unknown): value is Record<PropertyKey, unknown> =>
  value != null && typeof value === 'object'
const tableData = computed(() => props.data.filter(isTableRow))
const mobileRows = computed(() => {
  const result: { row: Record<PropertyKey, unknown>; parents: string[] }[] = []
  function append(rows: Record<PropertyKey, unknown>[], parents: string[] = []) {
    for (const row of rows) {
      result.push({ row, parents })
      if (Array.isArray(row.children)) append(row.children.filter(isTableRow), [...parents, String(row.name || row.id || '')])
    }
  }
  append(tableData.value)
  return result
})
const expandedKeys = ref(new Set<string>())
function toggleExpanded(event: Event, row: Record<PropertyKey, unknown>, index: number) {
  const key = rowIdentity(row, index)
  if ((event.target as HTMLDetailsElement).open) expandedKeys.value.add(key)
  else expandedKeys.value.delete(key)
  emit('expand-change', row, mobileRows.value.filter((entry, i) => expandedKeys.value.has(rowIdentity(entry.row, i))).map(entry => entry.row))
}
const visibleColumns = computed(() =>
  props.columns.filter((column) => column.visible !== false)
)
const mobileBusinessColumns = computed(() =>
  visibleColumns.value.filter(
    (column) => !['selection', 'index', 'expand'].includes(String(column.type || ''))
  )
)
const mobileExpandColumns = computed(() => visibleColumns.value.filter(column => column.type === 'expand'))
const mobileTitleColumn = computed(() =>
  mobileBusinessColumns.value.find((column) => column.mobileRole === 'title') ||
  mobileBusinessColumns.value.find(
    (column) => column.mobileRole !== 'operation' && column.prop !== 'operation'
  )
)
const mobileOperationColumn = computed(() =>
  mobileBusinessColumns.value.find((column) => column.mobileRole === 'operation') ||
  mobileBusinessColumns.value.find((column) => column.prop === 'operation')
)
const mobileBadgeColumns = computed(() =>
  mobileBusinessColumns.value.filter((column) => column.mobileRole === 'badge')
)
const mobileSummaryColumns = computed(() =>
  mobileBusinessColumns.value.filter((column) => column.mobileRole === 'summary')
)
const mobileDetailColumns = computed(() =>
  mobileBusinessColumns.value.filter((column) => {
    if (column === mobileTitleColumn.value || column === mobileOperationColumn.value) return false
    return column.mobileRole !== 'badge' && column.mobileRole !== 'summary'
  })
)

function cleanCol(column: TableColumn) {
  const {
    useSlot,
    slotName,
    formatter,
    useHeaderSlot,
    headerSlotName,
    visible,
    mobileRole,
    ...rest
  } = column
  return rest
}

function cellValue(column: TableColumn, row: Record<PropertyKey, unknown>) {
  if (!column.prop) return undefined
  return column.prop.split('.').reduce<unknown>((value, key) => isTableRow(value) ? value[key] : undefined, row)
}

function renderCell(column: TableColumn, row: Record<PropertyKey, unknown>, index: number) {
  const value = cellValue(column, row)
  const slotName = column.slotName || column.prop
  if (column.useSlot && slotName && slots[slotName]) {
    return slots[slotName]?.({ row, column, $index: index, prop: column.prop, value })
  }
  if (column.formatter) {
    return column.formatter(row, column, value, index)
  }
  return value == null || value === '' ? '-' : String(value)
}

function renderOptionalCell(
  column: TableColumn | undefined,
  row: Record<PropertyKey, unknown>,
  index: number
) {
  return column ? renderCell(column, row, index) : '-'
}

function rowIdentity(row: Record<PropertyKey, unknown>, index: number) {
  const id = row[props.rowKey || 'id']
  if (id != null) return String(id)
  return String(index)
}
</script>

<style scoped>
.art-table {
  min-width: 0;
}

.art-table__mobile-path {
  margin: 0 0 10px;
  color: var(--yc-color-text-muted);
  font-size: 12px;
  overflow-wrap: anywhere;
}

.art-table__mobile-expand {
  min-width: 0;
  margin-top: 12px;
  border-top: 1px solid var(--yc-color-border-light);
}

.art-table__mobile-expand summary {
  display: flex;
  align-items: center;
  min-height: 44px;
  color: var(--yc-color-primary);
  cursor: pointer;
}

.art-table__error {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto;
  align-items: center;
  gap: 10px;
  min-height: 56px;
  margin-bottom: 12px;
  padding: 8px 10px;
  border: 1px solid color-mix(in srgb, var(--yc-color-danger) 35%, var(--yc-color-border));
  border-radius: var(--yc-radius-control);
  background: color-mix(in srgb, var(--yc-color-danger) 6%, var(--yc-color-surface));
}

.art-table__error-icon {
  color: var(--yc-color-danger);
  font-size: 20px;
}

.art-table__error-copy {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
  color: var(--yc-color-text-secondary);
  font-size: 13px;
  overflow-wrap: anywhere;
}

.art-table__error-copy strong {
  color: var(--yc-color-text);
  font-size: 14px;
}

.art-table__desktop {
  width: 100%;
  overflow: clip;
  border: 1px solid var(--yc-color-border);
  border-radius: var(--yc-radius-panel);
  --el-table-border-color: var(--yc-color-border-light);
  --el-table-header-bg-color: var(--yc-color-table-header);
  --el-table-row-hover-bg-color: var(--yc-color-table-hover);
  --el-table-current-row-bg-color: var(--yc-color-primary-soft);
}

.art-table__desktop :deep(th.el-table__cell) {
  height: 40px;
  color: var(--yc-color-text-secondary);
  font-size: 13px;
  font-weight: 650;
}

.art-table__desktop :deep(td.el-table__cell) {
  height: 44px;
  color: var(--yc-color-text);
  font-size: 13px;
}

.art-table__page-size {
  width: 112px;
}

.art-table__pagination {
  display: flex;
  justify-content: flex-end;
  margin-top: 12px;
}

.art-table__mobile {
  overflow: hidden;
  border: 1px solid var(--yc-color-border);
  border-radius: var(--yc-radius-panel);
  background: var(--yc-color-surface);
}

.art-table__mobile-card {
  padding: 12px;
  border-bottom: 1px solid var(--yc-color-border-light);
}

.art-table__mobile-card:last-child {
  border-bottom: 0;
}

.art-table__mobile-heading {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px 12px;
}

.art-table__mobile-title {
  min-width: 0;
  flex: 1 1 auto;
  color: var(--yc-color-text);
  font-size: 14px;
  font-weight: 650;
  overflow-wrap: anywhere;
}

.art-table__mobile-badges {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 4px;
  flex: 0 1 auto;
  flex-wrap: wrap;
}

.art-table__mobile-summaries {
  margin-top: 6px;
}

.art-table__mobile-summary {
  color: var(--yc-color-text-secondary);
  font-size: 13px;
  overflow-wrap: anywhere;
}

.art-table__mobile-summary + .art-table__mobile-summary {
  margin-top: 4px;
}

.art-table__mobile-details {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 16px;
  margin: 12px 0 0;
}

.art-table__mobile-field {
  min-width: 0;
}

.art-table__mobile-field dt {
  margin-bottom: 4px;
  color: var(--yc-color-text-muted);
  font-size: 12px;
}

.art-table__mobile-field dd {
  min-width: 0;
  margin: 0;
  color: var(--yc-color-text-secondary);
  font-size: 13px;
  overflow-wrap: anywhere;
}

.art-table__mobile-actions {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-wrap: wrap;
  margin-top: 12px;
  padding-top: 8px;
  border-top: 1px solid var(--yc-color-border-subtle);
}

.art-table__mobile-actions :deep(.el-button),
.art-table__mobile-actions :deep(button),
.art-table__mobile-actions :deep(a) {
  min-width: 44px;
  min-height: 44px;
  margin: 0;
}

@media (max-width: 767px) {
  .art-table__page-status {
    padding: 0 12px;
    color: var(--yc-color-text-secondary);
    font-size: 14px;
  }

  .art-table__error {
    grid-template-columns: auto minmax(0, 1fr);
  }

  .art-table__error .el-button {
    grid-column: 2;
    min-height: 44px;
    justify-self: start;
  }

  .art-table__pagination {
    justify-content: center;
    overflow-x: auto;
  }

  .art-table__pagination :deep(.btn-prev),
  .art-table__pagination :deep(.btn-next),
  .art-table__pagination :deep(.el-pager li) {
    min-width: 44px;
    height: 44px;
  }

  .art-table__pagination :deep(.el-pagination__sizes),
  .art-table__pagination :deep(.el-pagination__jump),
  .art-table__pagination :deep(.el-pagination__total) {
    display: none;
  }
}
</style>
