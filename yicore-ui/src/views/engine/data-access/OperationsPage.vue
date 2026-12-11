<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <section class="data-page">
    <header><div><h1>数据操作</h1><p>发布带有输入、输出字段的数据能力，在流程中选择固定版本复用。</p></div><div class="toolbar"><ElInput v-model="keyword" aria-label="搜索数据操作" placeholder="搜索名称" clearable @keyup.enter="search" @clear="search" /><ElButton :loading="loading" @click="load">刷新</ElButton><ElButton v-if="canDevelop" type="primary" @click="editor?.open()">新建数据操作</ElButton></div></header>
    <ElAlert v-if="error" :title="error" type="error" :closable="false" role="alert" />
    <ElTabs v-model="tab" @tab-change="search"><ElTabPane label="已发布目录" name="catalog" /><ElTabPane v-if="canDevelop" label="操作开发" name="authoring" /></ElTabs>
    <div class="list-panel">
      <ArtTable row-key="id" v-if="tab === 'catalog'" :loading="loading" :data="rows" empty-text="暂无已授权的数据操作。发布后可在业务流程中使用。" :columns="[
        { prop: 'name', label: '操作名称', minWidth: 160, mobileRole: 'title' },
        { prop: 'description', label: '说明', minWidth: 200, showOverflowTooltip: true, mobileRole: 'summary' },
        { prop: 'type', label: '类型', width: 90, mobileRole: 'badge' },
        { label: '版本', width: 90, useSlot: true, slotName: 'cell3', mobileRole: 'badge' },
        { label: '操作', width: 140, useSlot: true, slotName: 'cell4', mobileRole: 'operation' }
      ]">
      <template #cell3="{ row }">v{{ row.version }}</template>
      <template #cell4="{ row }"><ElButton link type="primary" @click="showContract(row as OperationContract)">查看字段</ElButton></template>
    </ArtTable>
      <ArtTable row-key="id" v-else :loading="loading" :data="drafts" empty-text="暂无草稿。配置连接、查询和字段契约后发布。" :columns="[
        { prop: 'draft.name', label: '操作名称', minWidth: 150, mobileRole: 'title' },
        { prop: 'draft.code', label: '编码', minWidth: 140 },
        { prop: 'draft.type', label: '类型', width: 90, mobileRole: 'badge' },
        { label: '状态', minWidth: 130, useSlot: true, slotName: 'cell3', mobileRole: 'badge' },
        { label: '操作', width: 140, useSlot: true, slotName: 'cell4', mobileRole: 'operation' }
      ]">
      <template #cell3="{ row }">{{ row.publishedVersion ? `已发布 v${row.publishedVersion}` : '尚未发布' }}</template>
      <template #cell4="{ row }"><ElButton link type="primary" @click="editor?.open(row.id)">配置与发布</ElButton></template>
    </ArtTable>
      <ElPagination v-model:current-page="current" :page-size="30" :total="total" layout="total, prev, pager, next" @current-change="load" />
    </div>
    <OperationEditor v-if="canDevelop" ref="editor" @saved="load" />
    <ElDrawer v-model="detailsVisible" title="数据操作字段" size="min(620px, 100vw)"><template v-if="detail"><h2>{{ detail.name }}</h2><p>{{ detail.description }}</p><ElSelect :model-value="detail.version" aria-label="数据操作历史版本" placeholder="选择历史版本" @update:model-value="selectVersion"><ElOption v-for="item in versions" :key="item.version" :label="`v${item.version}`" :value="item.version" /></ElSelect><h2>输入字段</h2><SchemaSummary :schema="detail.inputSchema" /><h2>输出字段</h2><SchemaSummary :schema="detail.outputSchema" /><p class="help">在业务流程中添加“获取数据”步骤，选择此操作并绑定输入字段。</p></template></ElDrawer>
  </section>
</template>
<script setup lang="ts">
import ArtTable from '@/components/ArtTable.vue'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useUserStore } from '@/store/modules/user'
import { fetchOperations, fetchOperationDrafts, fetchOperationVersions, type OperationContract, type OperationDraft } from '@/api/engine/data-access'
import OperationEditor from './OperationEditor.vue'
import SchemaSummary from '@/components/schema/SchemaSummary.vue'
import { beginRequest, cancelRequest, createRequestOwner, ownsRequest, settleRequest } from '@/utils/request-owner'
const user = useUserStore(), canDevelop = computed(() => user.hasPermission('datasource:manage')), tab = ref('catalog'), keyword = ref(''), current = ref(1), total = ref(0), loading = ref(false), error = ref('')
const rows = ref<OperationContract[]>([]), drafts = ref<OperationDraft[]>([]), editor = ref<InstanceType<typeof OperationEditor>>(), detail = ref<OperationContract>(), versions = ref<OperationContract[]>([]), detailsVisible = ref(false)
let sequence = 0
const contractOwner = createRequestOwner()
async function load() { const seq = ++sequence; loading.value = true; error.value = ''; try { const params = { keyword: keyword.value, current: current.value }; if (tab.value === 'authoring' && canDevelop.value) { const result = await fetchOperationDrafts(params); if (seq === sequence) { drafts.value = result.list; total.value = result.total } } else { const result = await fetchOperations(params); if (seq === sequence) { rows.value = result.list; total.value = result.total } } } catch { if (seq === sequence) error.value = '数据操作加载失败，请刷新重试。' } finally { if (seq === sequence) loading.value = false } }
function search() { current.value = 1; void load() }
async function showContract(row: OperationContract) {
  const { sequence: seq, controller } = beginRequest(contractOwner)
  detail.value = row; versions.value = [row]; detailsVisible.value = true
  try { const result = await fetchOperationVersions(row.id, controller.signal); if (ownsRequest(contractOwner, seq, controller)) versions.value = result }
  catch { if (ownsRequest(contractOwner, seq, controller)) error.value = '历史版本加载失败，请重试。' }
  finally { settleRequest(contractOwner, seq, controller) }
}
function selectVersion(value: number) { detail.value = versions.value.find(v => v.version === value) }
onMounted(load)
watch(detailsVisible, visible => { if (!visible) cancelRequest(contractOwner) }, { flush: 'sync' })
onBeforeUnmount(() => { sequence++; cancelRequest(contractOwner) })
</script>
<style scoped src="./data-access.css"></style>
