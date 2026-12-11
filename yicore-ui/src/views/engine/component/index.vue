<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <FlowEditor v-if="editingId && canDevelop" :key="editingId" :id="editingId" component @close="editingId = undefined; load()" @saved="load" />
  <section v-else class="component-page">
    <header><div><h1>业务组件</h1><p>通过公开输入与输出复用业务能力。</p></div><div class="toolbar">
      <ElInput v-model="keyword" aria-label="搜索组件" placeholder="搜索组件名称" clearable @keyup.enter="search" @clear="search" />
      <ElButton :loading="loading" @click="load">刷新</ElButton>
      <ElButton v-if="canDevelop && user.hasPermission('component:edit')" type="primary" @click="creation?.open()">新建组件</ElButton>
    </div></header>
    <ElAlert v-if="error" :title="error" type="error" :closable="false" show-icon role="alert" />
    <ElTabs v-model="tab" @tab-change="search">
      <ElTabPane label="组件目录" name="catalog" />
      <ElTabPane v-if="canDevelop" label="组件开发" name="authoring" />
    </ElTabs>
    <ElSkeleton v-if="loading && !rows.length && !drafts.length" :rows="5" animated />
    <div v-else class="component-list">
      <ArtTable row-key="id" v-if="tab === 'catalog'" :loading="loading" :data="rows" empty-text="暂无可用组件。组件发布并授权后会显示在这里。" :columns="[
        { prop: 'name', label: '组件名称', minWidth: 170, mobileRole: 'title' },
        { prop: 'description', label: '说明', minWidth: 220, showOverflowTooltip: true, mobileRole: 'summary' },
        { prop: 'category', label: '分类', minWidth: 100 },
        { label: '版本', width: 90, useSlot: true, slotName: 'cell3', mobileRole: 'badge' },
        { label: '操作', width: 150, useSlot: true, slotName: 'cell4', mobileRole: 'operation' }
      ]">
      <template #cell3="{ row }">v{{ row.version }}</template>
      <template #cell4="{ row }"><ElButton link type="primary" @click="consumer?.open(row as BusinessComponent)">查看与调用</ElButton></template>
    </ArtTable>
      <ArtTable row-key="id" v-else :loading="loading" :data="drafts" empty-text="暂无组件草稿。新建组件，在规则画布中封装业务能力。" :columns="[
        { prop: 'draft.name', label: '组件名称', minWidth: 160, mobileRole: 'title' },
        { prop: 'draft.code', label: '编码', minWidth: 160 },
        { prop: 'revision', label: '草稿修订', width: 100 },
        { label: '发布状态', minWidth: 140, useSlot: true, slotName: 'cell3', mobileRole: 'badge' },
        { label: '操作', width: 140, useSlot: true, slotName: 'cell4', mobileRole: 'operation' }
      ]">
      <template #cell3="{ row }">{{ row.publishedVersion ? `已发布 v${row.publishedVersion}` : '尚未发布' }}</template>
      <template #cell4="{ row }"><ElButton link type="primary" @click="editingId = String(row.id)">编排规则</ElButton></template>
    </ArtTable>
      <ElPagination v-model:current-page="current" :page-size="30" :total="total" layout="total, prev, pager, next" @current-change="load" />
    </div>
    <ComponentCreateDialog v-if="canDevelop" ref="creation" @created="editingId = $event; tab = 'authoring'" />
    <ComponentRunDrawer ref="consumer" />
  </section>
</template>
<script setup lang="ts">
import ArtTable from '@/components/ArtTable.vue'
import { computed, onMounted, ref } from 'vue'
import { useUserStore } from '@/store/modules/user'
import { fetchBusinessComponents, fetchComponentDrafts, type BusinessComponent, type ComponentDraft } from '@/api/engine/business-component'
import ComponentCreateDialog from './ComponentCreateDialog.vue'
import FlowEditor from '../flow/FlowEditor.vue'
import ComponentRunDrawer from './ComponentRunDrawer.vue'
const user = useUserStore()
const canDevelop = computed(() => user.hasPermission('component:implementation:read'))
const tab = ref('catalog'), keyword = ref(''), loading = ref(false), error = ref(''), current = ref(1), total = ref(0)
const rows = ref<BusinessComponent[]>([]), drafts = ref<ComponentDraft[]>([])
const editingId = ref<string>()
const creation = ref<InstanceType<typeof ComponentCreateDialog>>(), consumer = ref<InstanceType<typeof ComponentRunDrawer>>()
let sequence = 0
async function load() {
  const seq = ++sequence; loading.value = true; error.value = ''
  try {
    const params = { keyword: keyword.value, current: current.value }
    if (tab.value === 'authoring' && canDevelop.value) { const page = await fetchComponentDrafts(params); if (seq === sequence) { drafts.value = page.list; total.value = page.total } }
    else { const page = await fetchBusinessComponents(params); if (seq === sequence) { rows.value = page.list; total.value = page.total } }
  } catch { if (seq === sequence) error.value = '组件加载失败，请刷新重试。' }
  finally { if (seq === sequence) loading.value = false }
}
function search() { current.value = 1; void load() }
onMounted(load)
</script>
<style scoped>
.component-page { display: flex; flex-direction: column; gap: 16px; min-width: 0; }
header { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 16px; }
h1 { margin: 0 0 8px; font-size: 22px; font-weight: 650; }
p { margin: 0; color: var(--yc-color-text-secondary); line-height: 1.6; }
.toolbar { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.toolbar .el-input { width: 220px; }
.component-list { padding: 18px; background: var(--yc-color-surface); border: 1px solid var(--yc-color-border); border-radius: var(--yc-radius-panel); min-width: 0; }
.el-pagination { margin-top: 18px; justify-content: flex-end; flex-wrap: wrap; }
@media (max-width: 600px) { .component-list { padding: 10px; } }
@media (max-width: 767px) { .toolbar { width: 100%; } .toolbar .el-input { width: 100%; } .toolbar .el-button + .el-button { margin-left: 0; } }
</style>
