<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <section v-loading="busy">
    <ElAlert v-if="error" :title="error" type="error" :closable="false" role="alert" />
    <p>退役后停止新增引用，已有发布版本可继续执行。紧急撤销会阻止后续执行，已经开始的请求保留原快照；已产生的外部结果不会撤销。</p>
    <ElTable :data="rows" empty-text="暂无已发布版本"><ElTableColumn prop="version" label="版本" width="80" /><ElTableColumn label="状态"><template #default="{ row }">{{ labels[row.status as ComponentVersionState['status']] }}</template></ElTableColumn><ElTableColumn label="操作" min-width="210"><template #default="{ row }">
      <ElButton v-if="row.status !== 'PUBLISHED'" link :disabled="busy" @click="change(Number(row.version), 'PUBLISHED')">恢复可用</ElButton>
      <ElButton v-if="row.status === 'PUBLISHED'" link :disabled="busy" @click="change(Number(row.version), 'RETIRED')">退役</ElButton>
      <ElButton v-if="row.status !== 'REVOKED'" link type="danger" :disabled="busy" @click="change(Number(row.version), 'REVOKED')">紧急撤销</ElButton>
    </template></ElTableColumn></ElTable>
  </section>
</template>
<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessageBox } from 'element-plus'
import { fetchComponentLifecycle, changeComponentLifecycle, type ComponentVersionState } from '@/api/engine/business-component'
const props = defineProps<{ id: string }>(), emit = defineEmits<{ changed: [] }>()
const labels = { PUBLISHED: '可用', RETIRED: '已退役', REVOKED: '已撤销' }, rows = ref<ComponentVersionState[]>([]), busy = ref(false), error = ref('')
async function load() { rows.value = await fetchComponentLifecycle(props.id) }
async function change(version: number, status: ComponentVersionState['status']) {
  const row = rows.value.find(r => r.version === version); if (!row || busy.value) return
  const answer = await ElMessageBox.prompt(`将 v${version} 设为${labels[status]}。请填写变更原因。`, '变更版本状态', { inputPlaceholder: '填写可供审计的变更原因', inputValidator: value => !!value?.trim() && value.length <= 500 || '原因需为 1–500 字', confirmButtonText: '确认变更', cancelButtonText: '取消' }).catch(() => null)
  if (!answer) return
  busy.value = true; error.value = ''
  try { await changeComponentLifecycle(props.id, row, status, answer.value); await load(); emit('changed') } catch (e) { error.value = e instanceof Error ? e.message : '状态更新失败，请刷新后重试。' } finally { busy.value = false }
}
onMounted(async () => { busy.value = true; try { await load() } catch { error.value = '版本状态加载失败。' } finally { busy.value = false } })
</script>
<style scoped>p { color: var(--yc-color-text-secondary); line-height: 1.6; }</style>
