<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <FlowEditor v-if="selected" :id="selected" :key="selected" @close="selected = undefined; load()" @saved="load" />
  <section v-else class="flows-page">
    <header><div><h1>业务流程</h1><p>组合组件、映射业务字段，并通过条件控制处理过程。</p></div><div class="toolbar"><ElInput v-model="keyword" aria-label="搜索业务流程" placeholder="搜索流程名称" clearable @keyup.enter="search" @clear="search" /><ElButton :loading="loading" @click="load">刷新</ElButton><ElButton v-if="user.hasPermission('flow:create')" type="primary" @click="creating = true">新建流程</ElButton></div></header>
    <ElAlert v-if="error" :title="error" type="error" :closable="false" show-icon role="alert" />
    <ArtTable row-key="id" :loading="loading" :data="rows" empty-text="暂无业务流程。新建流程后，可保存未完成的画布并逐步配置。" :columns="[
        { prop: 'name', label: '流程名称', minWidth: 180, mobileRole: 'title' },
        { label: '发布状态', minWidth: 140, useSlot: true, slotName: 'cell1', mobileRole: 'badge' },
        { label: '操作', minWidth: 310, useSlot: true, slotName: 'cell2', mobileRole: 'operation' }
      ]">
      <template #cell1="{ row }">{{ row.publishedVersion ? `已发布 v${row.publishedVersion}` : '尚未发布' }}</template>
      <template #cell2="{ row }"><ElButton link type="primary" @click="selected = row.id">打开画布</ElButton><ElButton v-if="user.hasPermission('flow:execute') && (user.session?.superAdmin || row.permissions.includes('flow:execute'))" link type="primary" title="试跑已发布版本" @click="goDebug(row)">去试跑</ElButton><ElButton v-if="user.hasPermission('flow:deploy')" link type="primary" @click="openDeploy(row)">环境晋级</ElButton></template>
    </ArtTable>
    <ElPagination v-model:current-page="current" :page-size="30" :total="total" layout="total, prev, pager, next" @current-change="load" />
    <ElDialog v-model="creating" title="新建业务流程" width="min(460px, calc(100vw - 32px))" :close-on-click-modal="false"><ElForm label-position="top" @submit.prevent="create"><ElFormItem label="流程名称"><ElInput v-model="newName" aria-label="新流程名称" placeholder="例如：订单审核" maxlength="128" @keyup.enter="create" /></ElFormItem></ElForm><template #footer><ElButton :disabled="busy" @click="creating = false">取消</ElButton><ElButton type="primary" :loading="busy" :disabled="!newName.trim()" @click="create">创建并打开</ElButton></template></ElDialog>
    <ElDialog v-model="deployOpen" title="环境晋级" width="min(900px, calc(100vw - 32px))" :close-on-click-modal="false"><ElTable :data="deployments" size="small"><ElTableColumn prop="name" label="环境" width="100" /><ElTableColumn label="版本" width="90"><template #default="{ row }">{{ row.version ? `v${row.version}` : '未部署' }}</template></ElTableColumn><ElTableColumn label="发布包" min-width="150"><template #default="{ row }"><ElButton v-if="row.packageHash" link type="primary" @click="openReleasePackage(row.packageHash)">{{ row.packageHash.slice(0, 12) }}…</ElButton><span v-else>—</span></template></ElTableColumn><ElTableColumn label="编译哈希" min-width="160"><template #default="{ row }">{{ row.hash || '—' }}</template></ElTableColumn><ElTableColumn prop="revision" label="修订号" width="80" /><ElTableColumn label="操作" width="190"><template #default="{ row, $index }"><ElButton v-if="$index < deployments.length - 1 && row.version && row.packageHash" link type="primary" :disabled="busy" @click="promoteAt($index)">晋级到{{ deployments[$index + 1]?.name }}</ElButton><ElButton link type="primary" :disabled="busy" @click="openHistory(row)">历史</ElButton></template></ElTableColumn></ElTable><ElAlert v-if="deployError" :title="deployError" type="error" :closable="false" show-icon /><template #footer><ElButton @click="deployOpen = false">关闭</ElButton></template></ElDialog>
    <ElDialog v-model="historyOpen" :title="`${historyEnvironment?.name || ''}部署历史`" width="min(980px, calc(100vw - 32px))" :close-on-click-modal="false"><ElTable :data="historyRows" size="small" empty-text="该环境暂无部署历史。"><ElTableColumn prop="version" label="版本" width="80"><template #default="{ row }">v{{ row.version }}</template></ElTableColumn><ElTableColumn label="发布包" min-width="150"><template #default="{ row }"><ElButton link type="primary" @click="openReleasePackage(row.packageHash)">{{ row.packageHash.slice(0, 12) }}…</ElButton></template></ElTableColumn><ElTableColumn label="前一版本" width="90"><template #default="{ row }">{{ row.previousVersion ? `v${row.previousVersion}` : '—' }}</template></ElTableColumn><ElTableColumn prop="deployedAt" label="部署时间" width="170" /><ElTableColumn prop="deployedBy" label="操作人" width="110" /><ElTableColumn prop="compiledHash" label="编译哈希" min-width="180" /><ElTableColumn label="操作" width="130"><template #default="{ row }"><ElButton v-if="canRollback(row)" link type="danger" :disabled="busy" @click="rollbackTo(row)">回滚到此版本</ElButton><span v-else-if="isCurrentVersion(row)" class="current-version">当前版本</span></template></ElTableColumn></ElTable><ElAlert v-if="deployError" :title="deployError" type="error" :closable="false" show-icon /><template #footer><ElButton @click="historyOpen = false">关闭</ElButton></template></ElDialog>
    <ElDialog v-model="packageOpen" title="流程发布包" width="min(760px, calc(100vw - 32px))" :close-on-click-modal="false"><template v-if="releasePackage"><dl class="package-summary"><dt>流程版本</dt><dd>v{{ releasePackage.flowVersion }}</dd><dt>编译哈希</dt><dd>{{ releasePackage.compiledHash }}</dd><dt>依赖清单哈希</dt><dd>{{ releasePackage.dependencyHash }}</dd><dt>发布包哈希</dt><dd>{{ releasePackage.packageHash }}</dd></dl><ElTable :data="releasePackage.dependencies" size="small" empty-text="该版本没有外部依赖。"><ElTableColumn prop="kind" label="依赖类型" width="140" /><ElTableColumn prop="code" label="标识" min-width="150" /><ElTableColumn prop="version" label="版本" width="100" /><ElTableColumn label="依赖哈希" min-width="180"><template #default="{ row }">{{ row.hash || row.implementationHash || '—' }}</template></ElTableColumn></ElTable></template><ElAlert v-if="packageError" :title="packageError" type="error" :closable="false" show-icon /><template #footer><ElButton @click="packageOpen = false">关闭</ElButton></template></ElDialog>
  </section>
</template>
<script setup lang="ts">
import ArtTable from '@/components/ArtTable.vue'
import { onMounted, onBeforeUnmount, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useUserStore } from '@/store/modules/user'
import { createFlow, fetchFlows, fetchFlowDeployments, fetchFlowDeploymentHistory, fetchFlowReleasePackage, promoteFlowDeployment, rollbackFlowDeployment, type FlowDeployment, type FlowDeploymentHistory, type FlowReleasePackage } from '@/api/engine/business-flow'
import type { FlowSummary } from '@/types/engine/business-flow'
import FlowEditor from './FlowEditor.vue'
import { emptyFlow } from './flow-model'
const user = useUserStore(), rows = ref<FlowSummary[]>([]), total = ref(0), current = ref(1), keyword = ref(''), loading = ref(false), error = ref('')
const selected = ref<string>(), creating = ref(false), busy = ref(false), newName = ref('')
const deployOpen = ref(false), deployError = ref(''), deployFlow = ref<FlowSummary>(), deployments = ref<FlowDeployment[]>([])
const historyOpen = ref(false), historyEnvironment = ref<FlowDeployment>(), historyRows = ref<FlowDeploymentHistory[]>([])
const packageOpen = ref(false), packageError = ref(''), releasePackage = ref<FlowReleasePackage>()
const router = useRouter()
let sequence = 0
async function load() { const seq = ++sequence; loading.value = true; error.value = ''; try { const page = await fetchFlows({ keyword: keyword.value, current: current.value }); if (seq === sequence) { rows.value = page.list; total.value = page.total } } catch { if (seq === sequence) error.value = '流程列表加载失败，请重试。' } finally { if (seq === sequence) loading.value = false } }
function search() { current.value = 1; void load() }
function goDebug(flow: FlowSummary) {
  if (!flow.publishedVersion) { ElMessage.warning('请先发布流程，再去试跑。'); return }
  void router.push({ path: '/engine/debug', query: { chainName: flow.code, flowId: flow.id } })
}
async function create() { if (busy.value || !newName.value.trim()) return; busy.value = true; try { selected.value = await createFlow(newName.value.trim(), emptyFlow()); creating.value = false; newName.value = '' } catch (failure: unknown) { error.value = failure instanceof Error ? failure.message : '创建失败，请重试。' } finally { busy.value = false } }
async function openDeploy(flow: FlowSummary) { deployFlow.value = flow; deployError.value = ''; deployments.value = []; deployOpen.value = true; try { deployments.value = await fetchFlowDeployments(flow.id) } catch (failure: unknown) { deployError.value = failure instanceof Error ? failure.message : '环境状态加载失败，请重试。' } }
function isFlowDeployment(row: unknown): row is FlowDeployment { return typeof row === 'object' && row !== null && 'code' in row && typeof row.code === 'string' && 'revision' in row && typeof row.revision === 'number' }
function isFlowDeploymentHistory(row: unknown): row is FlowDeploymentHistory { return typeof row === 'object' && row !== null && 'id' in row && typeof row.id === 'string' && 'version' in row && typeof row.version === 'number' && 'compiledHash' in row && typeof row.compiledHash === 'string' }
async function openHistory(row: unknown) { if (!isFlowDeployment(row) || !deployFlow.value) return; const environment = row; historyEnvironment.value = environment; historyRows.value = []; deployError.value = ''; historyOpen.value = true; try { historyRows.value = await fetchFlowDeploymentHistory(deployFlow.value.id, environment.code) } catch (failure: unknown) { deployError.value = failure instanceof Error ? failure.message : '部署历史加载失败，请重试。' } }
async function promote(source: FlowDeployment, target: FlowDeployment) { if (!deployFlow.value || !source.version || !source.packageHash || busy.value) return; busy.value = true; deployError.value = ''; try { await promoteFlowDeployment(deployFlow.value.id, { sourceEnvironment: source.code, targetEnvironment: target.code, packageHash: source.packageHash, expectedTargetRevision: target.revision }); deployments.value = await fetchFlowDeployments(deployFlow.value.id); ElMessage.success(`已将同一发布包晋级到${target.name}`) } catch (failure: unknown) { deployError.value = failure instanceof Error ? failure.message : '晋级失败，目标环境可能已更新。' } finally { busy.value = false } }
async function openReleasePackage(packageHash: string) { if (!deployFlow.value) return; packageOpen.value = true; releasePackage.value = undefined; packageError.value = ''; try { releasePackage.value = await fetchFlowReleasePackage(deployFlow.value.id, packageHash) } catch (failure: unknown) { packageError.value = failure instanceof Error ? failure.message : '发布包加载失败，请重试。' } }
function isCurrentVersion(row: unknown) { if (!isFlowDeploymentHistory(row)) return false; const current = deployments.value.find(item => item.code === historyEnvironment.value?.code); return current?.version === row.version && current.hash === row.compiledHash }
function canRollback(row: unknown) { return isFlowDeploymentHistory(row) && !!historyEnvironment.value && !isCurrentVersion(row) }
async function rollbackTo(row: unknown) {
  if (!isFlowDeploymentHistory(row)) return
  const flow = deployFlow.value, environment = historyEnvironment.value
  if (!flow || !environment || busy.value || isCurrentVersion(row)) return
  const current = deployments.value.find(item => item.code === environment.code)
  const confirmed = await ElMessageBox.confirm(
    `将${environment.name}当前版本 v${current?.version ?? '未部署'}切回历史版本 v${row.version}。后续新请求使用目标版本，在途执行继续使用原版本。`,
    '确认环境回滚', { type: 'warning', confirmButtonText: '回滚版本', cancelButtonText: '取消' })
    .then(() => true).catch(() => false)
  if (!confirmed) return
  busy.value = true; deployError.value = ''
  try {
    await rollbackFlowDeployment(flow.id, { environmentCode: environment.code, historyId: row.id, expectedTargetRevision: current?.revision ?? 0 })
    deployments.value = await fetchFlowDeployments(flow.id)
    historyRows.value = await fetchFlowDeploymentHistory(flow.id, environment.code)
    ElMessage.success(`已回滚到 v${row.version}`)
  } catch (failure: unknown) { deployError.value = failure instanceof Error ? failure.message : '回滚失败，目标环境可能已更新。' }
  finally { busy.value = false }
}
function promoteAt(index: number) { const source = deployments.value[index], target = deployments.value[index + 1]; if (source && target) void promote(source, target) }
onMounted(load); onBeforeUnmount(() => { ++sequence })
</script>
<style scoped>
.flows-page { display: flex; flex-direction: column; gap: 20px; min-width: 0; }
header, .toolbar { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; }
header { justify-content: space-between; }
h1 { margin: 0 0 8px; font-size: 22px; }
p { margin: 0; color: var(--yc-color-text-secondary); line-height: 1.6; }
.toolbar .el-input { width: 220px; }
.current-version { color: var(--yc-color-text-secondary); }
.package-summary { display: grid; grid-template-columns: minmax(110px, 150px) minmax(0, 1fr); gap: 8px 14px; margin: 0 0 16px; overflow-wrap: anywhere; }
.package-summary dt { color: var(--yc-color-text-secondary); }
.package-summary dd { margin: 0; font-family: var(--yc-font-mono, monospace); }
.el-pagination { justify-content: flex-end; flex-wrap: wrap; }
@media (max-width: 767px) { .toolbar { width: 100%; } .toolbar .el-input { width: 100%; } .toolbar .el-button + .el-button { margin-left: 0; } }
</style>
