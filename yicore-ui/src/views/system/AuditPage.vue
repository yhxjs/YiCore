<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <SystemPage title="操作审计" description="记录用户、角色、菜单和资源授权变更，保留操作者身份与操作时间。" :loading="loading" :error="error" @refresh="load">
    <template #actions>
      <label class="audit-date">开始时间<input v-model="from" type="datetime-local" aria-label="审计开始时间" /></label>
      <label class="audit-date">结束时间<input v-model="until" type="datetime-local" aria-label="审计结束时间" /></label>
      <ElInput v-model="keyword" placeholder="搜索操作者或操作编码" aria-label="搜索审计记录" clearable style="width: 260px" @keyup.enter="search" @clear="search" />
      <ElButton @click="search">查询</ElButton>
      <span class="audit-range-hint">默认最近 30 天；每次最多查询 31 天，包含归档记录。</span>
    </template>
    <ArtTable row-key="id" :loading="loading" :data="rows" empty-text="暂无操作记录" :columns="[
        { type: 'expand', useSlot: true, slotName: 'cell0' },
        { label: '时间', minWidth: 190, useSlot: true, slotName: 'cell1', mobileRole: 'title' },
        { prop: 'actorName', label: '操作者', minWidth: 130 },
        { prop: 'actorId', label: '用户标识', minWidth: 170 },
        { prop: 'action', label: '操作编码', minWidth: 180 },
        { prop: 'resourceType', label: '资源类型', width: 130 },
        { prop: 'resourceId', label: '资源标识', minWidth: 180 }
      ]">
      <template #cell0="{ row }"><pre class="audit-details">{{ formatted(row.details) }}</pre></template>
      <template #cell1="{ row }">{{ new Date(row.createdAt).toLocaleString('zh-CN', { hour12: false }) }}</template>
    </ArtTable>
    <ElPagination v-model:current-page="current" :page-size="20" :total="total" layout="total, prev, pager, next" @current-change="load" />
  </SystemPage>
</template>
<script setup lang="ts">
import ArtTable from '@/components/ArtTable.vue'
import { onMounted, ref } from 'vue'
import { fetchAudit, type AuditEntry } from '@/api/system'
import SystemPage from './SystemPage.vue'
const rows = ref<AuditEntry[]>([])
const keyword = ref('')
function localTime(date: Date) {
  return new Date(date.getTime() - date.getTimezoneOffset() * 60_000).toISOString().slice(0, 16)
}
const now = new Date()
const from = ref(localTime(new Date(now.getTime() - 30 * 86_400_000)))
const until = ref(localTime(new Date(now.getTime() + 60_000)))
const current = ref(1)
const total = ref(0)
const loading = ref(false)
const error = ref('')
let sequence = 0
async function load() {
  const request = ++sequence
  const start = new Date(from.value), end = new Date(until.value)
  const span = end.getTime() - start.getTime()
  if (!Number.isFinite(span) || span <= 0 || span > 31 * 86_400_000) {
    loading.value = false; error.value = '请选择有效时间范围，每次最多查询 31 天。'; return
  }
  loading.value = true; error.value = ''
  try { const page = await fetchAudit({ keyword: keyword.value, current: current.value, size: 20, from: start.toISOString(), until: end.toISOString() }); if (request === sequence) { rows.value = page.list; total.value = page.total } }
  catch { if (request === sequence) error.value = '审计记录加载失败，请刷新重试。' }
  finally { if (request === sequence) loading.value = false }
}
function search() { current.value = 1; void load() }
function formatted(details: string) { try { return JSON.stringify(JSON.parse(details), null, 2) } catch { return details } }
onMounted(load)
</script>
<style scoped>
.audit-details { margin: 16px 24px; white-space: pre-wrap; overflow-wrap: anywhere; color: var(--yc-color-text-secondary); }
.audit-date { display: flex; flex-direction: column; gap: 4px; font-size: 12px; }
.audit-date input { font: inherit; color: var(--yc-color-text-primary); background: var(--yc-color-surface); border: 1px solid var(--yc-color-border); border-radius: 4px; padding: 6px; }
.audit-range-hint { font-size: 12px; color: var(--yc-color-text-secondary); }
</style>
