<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <FlowEditor v-if="editingId && canDevelop" :key="editingId" :id="editingId" component decision-table @close="editingId = undefined; load()" @saved="load" />
  <section v-else class="decision-table-page">
    <header>
      <div><h1>决策表</h1><p>以固定版本管理条件规则，供业务流程按公开字段契约调用。</p></div>
      <div class="toolbar">
        <ElInput v-model="keyword" aria-label="搜索决策表" placeholder="搜索名称" clearable @keyup.enter="search" @clear="search" />
        <ElButton :loading="loading" @click="load">刷新</ElButton>
        <ElButton v-if="canDevelop && user.hasPermission('component:edit')" type="primary" @click="creation?.open()">新建决策表</ElButton>
      </div>
    </header>
    <ElAlert v-if="error" :title="error" type="error" :closable="false" show-icon role="alert" />
    <ElTabs v-model="tab" @tab-change="search">
      <ElTabPane label="已发布决策表" name="catalog" />
      <ElTabPane v-if="canDevelop" label="决策表草稿" name="authoring" />
    </ElTabs>
    <ElSkeleton v-if="loading && !rows.length && !drafts.length" :rows="5" animated />
    <div v-else class="decision-table-list">
      <ArtTable v-if="tab === 'catalog'" row-key="id" :loading="loading" :data="rows" empty-text="暂无已发布决策表。创建规则资产并发布后，会显示在这里。" :columns="[
        { prop: 'name', label: '决策表', minWidth: 170, mobileRole: 'title' },
        { prop: 'description', label: '说明', minWidth: 240, showOverflowTooltip: true, mobileRole: 'summary' },
        { label: '输入 / 输出', minWidth: 190, useSlot: true, slotName: 'contract' },
        { label: '固定版本', width: 110, useSlot: true, slotName: 'version', mobileRole: 'badge' },
        { label: '操作', width: 130, useSlot: true, slotName: 'operation', mobileRole: 'operation' }
      ]">
        <template #contract="{ row }">{{ fieldCount(row.inputSchema) }} 项输入 / {{ fieldCount(row.outputSchema) }} 项输出</template>
        <template #version="{ row }">v{{ row.version }}</template>
        <template #operation="{ row }"><ElButton link type="primary" @click="consumer?.open(row as BusinessComponent)">查看契约</ElButton></template>
      </ArtTable>
      <ArtTable v-else row-key="id" :loading="loading" :data="drafts" empty-text="暂无决策表草稿。新建后可配置规则、校验并发布。" :columns="[
        { prop: 'draft.name', label: '决策表', minWidth: 170, mobileRole: 'title' },
        { prop: 'draft.code', label: '编码', minWidth: 170 },
        { prop: 'revision', label: '草稿修订', width: 110 },
        { label: '发布状态', minWidth: 140, useSlot: true, slotName: 'status', mobileRole: 'badge' },
        { label: '操作', width: 150, useSlot: true, slotName: 'edit', mobileRole: 'operation' }
      ]">
        <template #status="{ row }">{{ row.publishedVersion ? `已发布 v${row.publishedVersion}` : '尚未发布' }}</template>
        <template #edit="{ row }"><ElButton link type="primary" @click="editingId = String(row.id)">编辑规则</ElButton></template>
      </ArtTable>
      <ElPagination v-model:current-page="current" :page-size="30" :total="total" layout="total, prev, pager, next" @current-change="load" />
    </div>
    <ComponentCreateDialog v-if="canDevelop" ref="creation" decision-table @created="created" />
    <ComponentRunDrawer ref="consumer" />
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import ArtTable from '@/components/ArtTable.vue'
import { useUserStore } from '@/store/modules/user'
import { fetchBusinessComponents, fetchComponentDrafts, type BusinessComponent, type ComponentDraft } from '@/api/engine/business-component'
import ComponentCreateDialog from '../component/ComponentCreateDialog.vue'
import ComponentRunDrawer from '../component/ComponentRunDrawer.vue'
import FlowEditor from '../flow/FlowEditor.vue'

const category = 'DECISION_TABLE'
const user = useUserStore()
const canDevelop = computed(() => user.hasPermission('component:implementation:read'))
const tab = ref('catalog'), keyword = ref(''), loading = ref(false), error = ref(''), current = ref(1), total = ref(0)
const rows = ref<BusinessComponent[]>([]), drafts = ref<ComponentDraft[]>([]), editingId = ref<string>()
const creation = ref<InstanceType<typeof ComponentCreateDialog>>(), consumer = ref<InstanceType<typeof ComponentRunDrawer>>()
let sequence = 0

function fieldCount(schema: BusinessComponent['inputSchema']) { return Object.keys(schema.properties ?? {}).length }
function created(id: string) { editingId.value = id; tab.value = 'authoring' }
function search() { current.value = 1; void load() }

async function load() {
  const request = ++sequence
  loading.value = true
  error.value = ''
  try {
    const params = { keyword: keyword.value.trim(), current: current.value, category }
    if (tab.value === 'authoring' && canDevelop.value) {
      const page = await fetchComponentDrafts(params)
      if (request === sequence) { drafts.value = page.list; total.value = page.total }
    } else {
      const page = await fetchBusinessComponents(params)
      if (request === sequence) { rows.value = page.list; total.value = page.total }
    }
  } catch {
    if (request === sequence) error.value = '决策表加载失败，请刷新重试。'
  } finally {
    if (request === sequence) loading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.decision-table-page { display: flex; min-width: 0; flex-direction: column; gap: 16px; }
header { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 16px; }
h1 { margin: 0 0 8px; font-size: 22px; font-weight: 650; }
p { margin: 0; color: var(--yc-color-text-secondary); line-height: 1.6; }
.toolbar { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.toolbar .el-input { width: 220px; }
.decision-table-list { min-width: 0; padding: 18px; border: 1px solid var(--yc-color-border); border-radius: var(--yc-radius-panel); background: var(--yc-color-surface); }
.el-pagination { flex-wrap: wrap; justify-content: flex-end; margin-top: 18px; }
@media (max-width: 767px) { .toolbar, .toolbar .el-input { width: 100%; } .decision-table-list { padding: 10px; } }
</style>
