<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div class="script-page art-full-height">
    <Transition name="script-view" mode="out-in">
      <ScriptWorkbench
        v-if="workspaceVisible"
        :key="`${workspaceType}-${currentScript?.id ?? 'new'}`"
        :mode="workspaceType"
        :script-data="currentScript"
        @close="handleWorkspaceClose"
        @success="handleWorkspaceSuccess"
      />

      <section v-else class="script-list-view" aria-labelledby="script-page-title">
        <header class="script-page__header">
          <h1 id="script-page-title">脚本管理</h1>
          <ElButton v-if="can('script:edit')" type="primary" :icon="Plus" @click="openWorkspace('add')">
            新增脚本
          </ElButton>
        </header>

        <div class="script-risk-note" data-testid="script-risk-note">
          <ElIcon><Warning /></ElIcon>
          <span>脚本将在服务端动态执行，请限制维护权限，并在发布前完成校验与试跑</span>
        </div>

        <ElCard class="art-table-card script-list-card" shadow="never">
          <ArtTableHeader
            v-model:showSearchBar="showSearchBar"
            :loading="loading"
            :total="pagination.total"
            @refresh="refreshData"
          />

          <ScriptSearch
            v-show="showSearchBar"
            v-model="searchForm"
            @search="handleSearch"
            @reset="handleReset"
          />

          <ArtTable
            :loading="loading"
            :error="error"
            :data="data"
            :columns="columns"
            :pagination="pagination"
            @pagination:size-change="handleSizeChange"
            @pagination:current-change="handleCurrentChange"
            @retry="retry"
          />
        </ElCard>
      </section>
    </Transition>
  </div>
</template>

<script setup lang="ts">
  import { defineAsyncComponent, h } from 'vue'
  import { ElButton, ElIcon, ElMessage, ElMessageBox, ElSwitch, ElTag } from 'element-plus'
  import { Delete, Document, EditPen, Plus, Warning } from '@element-plus/icons-vue'
  import { useResourcePermission } from '@/hooks/core/useResourcePermission'
  import { useTable } from '@/hooks/core/useTable'
  import {
    fetchDeleteScript,
    fetchEnableScript,
    fetchScriptList,
    type YcScriptVO
  } from '@/api/engine/script'
  import ScriptSearch from './modules/script-search.vue'
  import { getPublishStatusMeta } from './modules/script-status'

  const ScriptWorkbench = defineAsyncComponent(
    () => import('./modules/script-workbench.vue')
  )

  defineOptions({ name: 'EngineScript' })

  const { can } = useResourcePermission()
  const showSearchBar = ref(true)
  const workspaceVisible = ref(false)
  const workspaceType = ref<'add' | 'edit'>('add')
  const currentScript = ref<YcScriptVO>()
  const enableChangingIds = reactive(new Set<string>())

  const initialSearchState = {
    scriptCode: undefined as string | undefined,
    scriptName: undefined as string | undefined,
    language: undefined as string | undefined,
    enable: undefined as number | undefined
  }

  const searchForm = ref({ ...initialSearchState })

  const {
    columns,
    data,
    loading,
    error,
    pagination,
    getData,
    searchParams,
    resetSearchParams,
    handleSizeChange,
    handleCurrentChange,
    refreshData,
    retry
  } = useTable({
    core: {
      apiFn: fetchScriptList,
      apiParams: { current: 1, size: 20 },
      columnsFactory: () => [
        {
          prop: 'scriptName',
          label: '脚本',
          minWidth: 230,
          mobileRole: 'title',
          formatter: (row: YcScriptVO) => h('div', { class: 'script-identity' }, [
            h(ElIcon, { class: 'script-identity__icon', 'aria-hidden': 'true' }, () => h(Document)),
            h('div', { class: 'script-identity__content' }, [
              h('strong', { title: row.scriptName || row.scriptCode || '' }, row.scriptName || row.scriptCode || '-'),
              h('span', { class: 'mono', title: row.scriptCode || '' }, row.scriptCode || '-')
            ])
          ])
        },
        {
          prop: 'language',
          label: '语言',
          width: 100,
          align: 'center',
          headerAlign: 'center',
          mobileRole: 'badge',
          formatter: (row: YcScriptVO) =>
            h(ElTag, { size: 'small', type: 'info', effect: 'plain' }, () => row.language || '-')
        },
        {
          prop: 'enable',
          label: '运行状态',
          width: 138,
          align: 'center',
          headerAlign: 'center',
          mobileRole: 'badge',
          formatter: (row: YcScriptVO) => h('div', { class: 'script-enable-cell' }, [
            h(ElSwitch, {
              modelValue: row.enable === 1,
              loading: row.id != null && enableChangingIds.has(String(row.id)),
              disabled: row.id == null || !can('script:publish', row),
              'aria-label': `${row.enable === 1 ? '停用' : '启用'}${row.scriptName || row.scriptCode || '脚本'}`,
              beforeChange: () => handleEnable(row)
            }),
            h('span', row.enable === 1 ? '启用' : '停用')
          ])
        },
        {
          prop: 'draftVersionNo',
          label: '版本',
          minWidth: 166,
          align: 'center',
          headerAlign: 'center',
          mobileRole: 'detail',
          formatter: (row: YcScriptVO) => h('div', { class: 'script-versions-cell' }, [
            h('span', { class: 'script-version script-version--draft' },
              row.draftVersionNo == null ? '暂无草稿' : `草稿 v${row.draftVersionNo}`),
            h('span', { class: 'script-version-divider', 'aria-hidden': 'true' }, '/'),
            h('span', { class: 'script-version script-version--published' },
              row.publishedVersionNo == null ? '未发布' : `已发布 v${row.publishedVersionNo}`)
          ])
        },
        {
          prop: 'publishStatus',
          label: '发布状态',
          width: 132,
          align: 'center',
          headerAlign: 'center',
          mobileRole: 'badge',
          formatter: (row: YcScriptVO) => {
            const meta = getPublishStatusMeta(row.publishStatus)
            return h(ElTag, { size: 'small', type: meta.type }, () => meta.label)
          }
        },
        {
          prop: 'updateTime',
          label: '更新时间',
          width: 170,
          align: 'center',
          headerAlign: 'center',
          mobileRole: 'detail',
          formatter: (row: YcScriptVO) => row.updateTime || '-'
        },
        {
          prop: 'operation',
          label: '操作',
          width: 104,
          align: 'center',
          headerAlign: 'center',
          fixed: 'right',
          mobileRole: 'operation',
          formatter: (row: YcScriptVO) => {
            const name = row.scriptName || row.scriptCode || '脚本'
            return h('div', { class: 'script-row-actions' }, [
              h(ElButton, {
                text: true,
                type: 'primary',
                size: 'small',
                icon: EditPen,
                title: `${can('script:edit', row) ? '编辑' : '查看'}${name}`,
                'aria-label': `${can('script:edit', row) ? '编辑' : '查看'}${name}`,
                onClick: () => openWorkspace('edit', row)
              }),
              can('script:edit', row) ? h(ElButton, {
                text: true,
                type: 'danger',
                size: 'small',
                icon: Delete,
                title: `删除${name}`,
                'aria-label': `删除${name}`,
                onClick: () => handleDelete(row)
              }) : null
            ])
          }
        }
      ]
    }
  })

  function openWorkspace(type: 'add' | 'edit', row?: YcScriptVO) {
    workspaceType.value = type
    currentScript.value = row
    workspaceVisible.value = true
  }

  function handleWorkspaceClose() {
    workspaceVisible.value = false
    currentScript.value = undefined
  }

  function handleWorkspaceSuccess() {
    void refreshData()
  }

  function handleSearch(params: Record<string, unknown>) {
    Object.assign(searchParams, params)
    void getData()
  }

  function handleReset() {
    Object.assign(searchForm.value, initialSearchState)
    resetSearchParams()
    void getData()
  }

  async function handleEnable(row: YcScriptVO) {
    if (row.id == null) return false
    const next = row.enable === 1 ? 0 : 1
    const action = next === 1 ? '启用' : '停用'
    const name = row.scriptName || row.scriptCode || '当前脚本'
    try {
      await ElMessageBox.confirm(`确认${action}脚本「${name}」吗？`, `${action}脚本`, {
        confirmButtonText: `确认${action}`,
        cancelButtonText: '取消',
        type: 'warning'
      })
    } catch {
      return false
    }

    const key = String(row.id)
    enableChangingIds.add(key)
    try {
      await fetchEnableScript(row.id, next)
      row.enable = next
      ElMessage.success(`${action}成功`)
      return true
    } finally {
      enableChangingIds.delete(key)
    }
  }

  async function handleDelete(row: YcScriptVO) {
    if (row.id == null) return
    const name = row.scriptName || row.scriptCode || '当前脚本'
    try {
      await ElMessageBox.confirm(`删除后无法恢复，确认删除脚本「${name}」吗？`, '删除脚本', {
        confirmButtonText: '确认删除',
        cancelButtonText: '取消',
        type: 'warning'
      })
    } catch {
      return
    }

    try {
      await fetchDeleteScript(row.id)
    } catch {
      return
    }
    ElMessage.success('删除成功')
    void refreshData()
  }
</script>

<style scoped>
  .script-page {
    min-width: 0;
  }

  .script-list-view {
    min-width: 0;
  }

  .script-page__header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    min-height: 52px;
    margin-bottom: 10px;
  }

  .script-page__header h1 {
    margin: 0;
    color: var(--yc-color-text);
    font-size: 20px;
    line-height: 1.3;
  }

  .script-risk-note {
    display: flex;
    align-items: center;
    gap: 8px;
    min-height: 36px;
    margin-bottom: 10px;
    padding: 7px 10px;
    border-left: 3px solid var(--yc-color-warning);
    border-radius: var(--yc-radius-control);
    background: color-mix(in srgb, var(--yc-color-warning) 7%, var(--yc-color-surface));
    color: var(--yc-color-text-secondary);
    font-size: 12px;
  }

  .script-risk-note .el-icon {
    flex: 0 0 auto;
    color: var(--yc-color-warning);
  }

  .script-list-card :deep(.el-card__body) {
    padding: 0;
  }

  .script-list-card :deep(.art-table-header) {
    min-height: 54px;
    margin: 0;
    padding: 8px 12px;
  }

  .script-list-card :deep(.art-table__desktop),
  .script-list-card :deep(.art-table__mobile) {
    border-top: 1px solid var(--yc-color-border);
  }

  .script-list-card :deep(.art-table__desktop td.el-table__cell) {
    padding-top: 4px;
    padding-bottom: 4px;
  }

  .script-list-card :deep(.art-table__pagination) {
    padding: 10px 12px;
  }

  .script-list-card :deep(.script-identity) {
    display: grid;
    grid-template-columns: 32px minmax(0, 1fr);
    align-items: center;
    gap: 9px;
    min-width: 0;
    text-align: left;
  }

  .script-list-card :deep(.script-identity__icon) {
    display: grid;
    width: 32px;
    height: 32px;
    place-items: center;
    border-radius: var(--yc-radius-control);
    background: var(--yc-color-primary-soft);
    color: var(--yc-color-primary-hover);
  }

  .script-list-card :deep(.script-identity__content) {
    display: grid;
    gap: 3px;
    min-width: 0;
  }

  .script-list-card :deep(.script-identity__content strong),
  .script-list-card :deep(.script-identity__content span) {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .script-list-card :deep(.script-identity__content strong) {
    color: var(--yc-color-text);
    font-size: 13px;
    font-weight: 650;
  }

  .script-list-card :deep(.script-identity__content span) {
    color: var(--yc-color-text-muted);
    font-size: 11px;
  }

  .script-list-card :deep(.script-versions-cell) {
    display: flex;
    align-items: center;
    justify-content: center;
    gap: 6px;
    color: var(--yc-color-text-secondary);
    font-size: 11px;
    white-space: nowrap;
  }

  .script-list-card :deep(.script-enable-cell) {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    gap: 7px;
    color: var(--yc-color-text-secondary);
    font-size: 12px;
    white-space: nowrap;
  }

  .script-list-card :deep(.script-version--draft) {
    color: var(--yc-color-warning);
  }

  .script-list-card :deep(.script-version--published) {
    color: var(--yc-color-success);
  }

  .script-list-card :deep(.script-version-divider) {
    color: var(--yc-color-border-strong);
  }

  .script-list-card :deep(.script-row-actions) {
    display: flex;
    align-items: center;
    justify-content: center;
    gap: 2px;
  }

  .script-list-card :deep(.script-row-actions .el-button) {
    width: 34px;
    height: 34px;
    margin: 0;
    padding: 0;
  }

  .mono {
    font-family: "Cascadia Code", "SFMono-Regular", Consolas, monospace;
  }

  .script-view-enter-active,
  .script-view-leave-active {
    transition:
      opacity var(--yc-duration-fast) var(--yc-ease-out),
      transform var(--yc-duration-fast) var(--yc-ease-out);
  }

  .script-view-enter-from,
  .script-view-leave-to {
    opacity: 0;
    transform: translateY(4px);
  }

  @media (max-width: 767px) {
    .script-page__header {
      min-height: 48px;
      margin-bottom: 8px;
    }

    .script-page__header h1 {
      font-size: 18px;
    }

    .script-page__header .el-button {
      min-height: 44px;
    }

    .script-risk-note {
      align-items: flex-start;
      margin-bottom: 8px;
      font-size: 11px;
      line-height: 1.5;
    }

    .script-list-card :deep(.art-table-header) {
      min-height: 60px;
      padding: 8px 10px;
    }

    .script-list-card :deep(.script-row-actions .el-button) {
      width: 44px;
      height: 44px;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .script-view-enter-active,
    .script-view-leave-active {
      transition: none;
    }
  }
</style>
