<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <section v-loading="busy">
    <p>在样例试跑中保存输入、模拟输出与预期结果。发布{{ component ? '组件' : '流程' }}时，已保存的样例必须全部通过。</p>
    <ElAlert v-if="error" :title="error" type="error" :closable="false" role="alert" />
    <ElTable :data="rows" empty-text="尚未保存回归样例"><ElTableColumn prop="name" label="样例" /><ElTableColumn v-if="editable" label="操作" width="100"><template #default="{ row }"><ElButton link type="danger" :disabled="busy" @click="remove(String(row.id))">删除</ElButton></template></ElTableColumn></ElTable>
    <ElButton type="primary" :disabled="busy || !rows.length" @click="run">运行全部样例</ElButton>
    <ElTable v-if="report" :data="report.cases"><ElTableColumn prop="name" label="样例" /><ElTableColumn label="结果"><template #default="{ row }"><ElTag :type="row.success ? 'success' : 'danger'">{{ row.success ? '通过' : '失败' }}</ElTag><p>{{ row.message }}</p></template></ElTableColumn></ElTable>
    <p>样例使用模拟数据，不会调用外部系统。请使用人工构造或脱敏的参考数据；保存后加密存储，列表与审计只显示名称和结果。</p>
  </section>
</template>
<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessageBox } from 'element-plus'
import type { FlowDraft } from '@/types/engine/business-flow'
import { fetchComponentTestCases, deleteComponentTestCase, runComponentTestCases } from '@/api/engine/business-component'
import { fetchFlowTestCases, deleteFlowTestCase, runFlowTestCases, type FlowTestCase, type FlowTestReport } from '@/api/engine/business-flow'
const props = defineProps<{ draft: FlowDraft; component?: boolean; editable: boolean }>()
const rows = ref<FlowTestCase[]>([]), report = ref<FlowTestReport>(), busy = ref(false), error = ref('')
async function action(task: () => Promise<void>) { if (busy.value) return; busy.value = true; error.value = ''; try { await task() } catch (e) { error.value = e instanceof Error ? e.message : '操作失败，请重试。' } finally { busy.value = false } }
async function run() { await action(async () => { report.value = await (props.component ? runComponentTestCases : runFlowTestCases)(props.draft) }) }
async function remove(id: string) {
  const row = rows.value.find(row => row.id === id); if (!row) return
  if (!await ElMessageBox.confirm(`删除样例“${row.name}”后，该样例将不再阻止发布。`, '删除回归样例', { confirmButtonText: '删除', cancelButtonText: '保留', type: 'warning' }).then(() => true).catch(() => false)) return
  await action(async () => { await (props.component ? deleteComponentTestCase : deleteFlowTestCase)(props.draft.id, row); rows.value = await (props.component ? fetchComponentTestCases : fetchFlowTestCases)(props.draft.id); report.value = undefined })
}
onMounted(() => action(async () => { rows.value = await (props.component ? fetchComponentTestCases : fetchFlowTestCases)(props.draft.id) }))
</script>
<style scoped>p { color: var(--yc-color-text-secondary); line-height: 1.6; } .el-button { margin-block: 16px; }</style>
