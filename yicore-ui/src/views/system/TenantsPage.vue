<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <SystemPage title="租户管理" description="管理租户、用户与数据归属。停用租户会撤销其用户会话并阻止新执行。" :loading="loading" :error="error" @refresh="load">
    <template #actions><ElButton type="primary" @click="open()">新增租户</ElButton></template>
    <ArtTable row-key="id" :data="tenants" empty-text="暂无租户，请先新增租户" :columns="[
        { prop: 'name', label: '租户名称', minWidth: 160, mobileRole: 'title' },
        { prop: 'code', label: '稳定编码', minWidth: 150 },
        { prop: 'description', label: '说明', minWidth: 200, showOverflowTooltip: true, mobileRole: 'summary' },
        { prop: 'userCount', label: '用户数', width: 90 },
        { label: '状态', width: 90, useSlot: true, slotName: 'cell4', mobileRole: 'badge' },
        { label: '操作', minWidth: 200, useSlot: true, slotName: 'cell5', mobileRole: 'operation' }
      ]">
      <template #cell4="{ row }"><ElTag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</ElTag></template>
      <template #cell5="{ row }"><ElButton link type="primary" @click="router.push({ path: '/system/users', query: { tenantId: row.id } })">管理用户</ElButton><ElButton link :disabled="row.id === '1'" @click="open(row as Tenant)">编辑租户</ElButton></template>
    </ArtTable>
    <section class="resource-section" aria-labelledby="resource-heading">
      <h2 id="resource-heading">数据归属</h2>
      <p>调整归属后，原租户的资源授权会清除。历史运行记录保留原归属；引用其他租户数据的流程将停止执行，需同步调整依赖归属。</p>
      <div class="resource-filters">
        <ElSelect v-model="resourceType" aria-label="数据类型" style="width: 150px" @change="search" placeholder="请选择数据类型"><ElOption v-for="(label, type) in resourceTypes" :key="type" :label="label" :value="type" /></ElSelect>
        <ElSelect v-model="tenantFilter" aria-label="所属租户" clearable placeholder="所有租户" style="width: 180px" @change="search"><ElOption v-for="tenant in tenants" :key="tenant.id" :label="tenant.name" :value="tenant.id" /></ElSelect>
        <ElInput v-model="keyword" aria-label="搜索数据" placeholder="搜索名称" clearable style="width: 220px" @keyup.enter="search" @clear="search" />
        <ElButton @click="search">查询</ElButton>
      </div>
      <ElAlert v-if="resourceError" :title="resourceError" type="error" :closable="false" />
      <ArtTable row-key="id" :loading="resourceLoading" :data="resources" empty-text="当前条件下没有数据" :columns="[
        { prop: 'name', label: '数据名称', minWidth: 200, mobileRole: 'title' },
        { prop: 'tenantName', label: '所属租户', minWidth: 170 },
        { label: '操作', width: 140, useSlot: true, slotName: 'cell2', mobileRole: 'operation' }
      ]">
      <template #cell2="{ row }"><ElButton link type="primary" @click="assignTarget = row as TenantResource; targetTenant = row.tenantId; assignmentError = ''">更改租户</ElButton></template>
    </ArtTable>
      <ElPagination v-model:current-page="current" :page-size="30" :total="total" layout="total, prev, pager, next" @current-change="loadResources" />
    </section>
  </SystemPage>
  <ElDrawer v-model="visible" :title="editing ? '编辑租户' : '新增租户'" size="min(100vw, 500px)" :close-on-click-modal="false" :before-close="close" destroy-on-close>
    <ElAlert v-if="formError" :title="formError" type="error" :closable="false" />
    <ElForm ref="formRef" :model="form" label-position="top" :disabled="busy" @submit.prevent="save">
      <ElFormItem label="租户名称" prop="name" :rules="[{ required: true, whitespace: true, message: '请输入租户名称' }]"><ElInput v-model="form.name" maxlength="128" /></ElFormItem>
      <ElFormItem label="租户编码" prop="code" :rules="[{ required: true, pattern: /^[A-Za-z][A-Za-z0-9_-]{1,63}$/, message: '以字母开头，2–64 位字母、数字、下划线或短横线' }]"><ElInput v-model="form.code" :disabled="!!editing" maxlength="64" /></ElFormItem>
      <ElFormItem label="说明"><ElInput v-model="form.description" type="textarea" :rows="3" maxlength="512" /></ElFormItem>
      <ElFormItem label="租户状态"><ElSwitch v-model="form.enabled" active-text="启用" inactive-text="停用" /></ElFormItem>
      <p>创建后进入“管理用户”，先新增一位租户管理员。租户管理员可继续新增本租户用户。</p>
      <ElButton native-type="submit" type="primary" :loading="busy">保存租户</ElButton>
    </ElForm>
  </ElDrawer>
  <ElDialog :model-value="!!assignTarget" title="更改数据所属租户" width="min(480px, 94vw)" :close-on-click-modal="false" :before-close="close" @update:model-value="value => { if (!value) assignTarget = undefined }">
    <p>{{ assignTarget?.name }} · 当前租户：{{ assignTarget?.tenantName }}</p>
    <ElSelect v-model="targetTenant" aria-label="目标租户" style="width: 100%" placeholder="请选择租户"><ElOption v-for="tenant in tenants" :key="tenant.id" :value="tenant.id" :label="tenant.name" :disabled="!tenant.enabled" /></ElSelect>
    <ElAlert v-if="assignmentError" :title="assignmentError" type="error" :closable="false" />
    <template #footer><ElButton :disabled="busy" @click="assignTarget = undefined">取消</ElButton><ElButton type="primary" :loading="busy" :disabled="targetTenant === assignTarget?.tenantId" @click="assign">确认更改</ElButton></template>
  </ElDialog>
</template>
<script setup lang="ts">
import ArtTable from '@/components/ArtTable.vue'
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, type FormInstance } from 'element-plus'
import { assignResourceTenant, fetchTenants, fetchTenantResources, saveTenant, type Tenant, type TenantRequest, type TenantResource, type TenantResourceType } from '@/api/system'
import SystemPage from './SystemPage.vue'
const router = useRouter()
const tenants = ref<Tenant[]>([]), resources = ref<TenantResource[]>([])
const loading = ref(false), resourceLoading = ref(false), busy = ref(false), visible = ref(false)
const error = ref(''), resourceError = ref(''), formError = ref(''), assignmentError = ref('')
const editing = ref<Tenant>(), assignTarget = ref<TenantResource>(), targetTenant = ref('')
const formRef = ref<FormInstance>()
const form = reactive<TenantRequest>({ code: '', name: '', description: '', enabled: true })
const resourceTypes = { FLOW: '业务流程', COMPONENT: '业务组件', CONNECTION: '数据连接', OPERATION: '数据操作', SCRIPT: '脚本', CONSUMER: '业务接入' }
const resourceType = ref<TenantResourceType>('FLOW'), tenantFilter = ref(''), keyword = ref(''), current = ref(1), total = ref(0)
let sequence = 0
async function load() {
  loading.value = true; error.value = ''
  try { tenants.value = await fetchTenants(); await loadResources() }
  catch { error.value = '租户加载失败，请刷新重试。' }
  finally { loading.value = false }
}
async function loadResources() {
  const request = ++sequence; resourceLoading.value = true; resourceError.value = ''
  try {
    const page = await fetchTenantResources({ type: resourceType.value, tenantId: tenantFilter.value || undefined, keyword: keyword.value, current: current.value })
    if (request === sequence) { resources.value = page.list; total.value = page.total }
  } catch { if (request === sequence) resourceError.value = '数据加载失败，请重新查询。' }
  finally { if (request === sequence) resourceLoading.value = false }
}
function search() { current.value = 1; void loadResources() }
function open(tenant?: Tenant) {
  editing.value = tenant; formError.value = ''
  Object.assign(form, { code: tenant?.code || '', name: tenant?.name || '', description: tenant?.description || '', enabled: tenant?.enabled ?? true, revision: tenant?.revision })
  visible.value = true
}
function close(done: () => void) { if (!busy.value) done() }
async function save() {
  if (busy.value || !await formRef.value?.validate().catch(() => false)) return
  busy.value = true; formError.value = ''
  try { await saveTenant(editing.value?.id, form); visible.value = false; ElMessage.success('租户已保存'); await load() }
  catch (failure: unknown) { formError.value = failure instanceof Error ? failure.message : '保存失败，请重试。' }
  finally { busy.value = false }
}
async function assign() {
  if (busy.value || !assignTarget.value || !targetTenant.value) return
  busy.value = true; assignmentError.value = ''
  try { await assignResourceTenant(assignTarget.value, targetTenant.value); assignTarget.value = undefined; ElMessage.success('数据归属已更新'); await loadResources() }
  catch (failure: unknown) { assignmentError.value = failure instanceof Error ? failure.message : '归属更新失败，请重试。' }
  finally { busy.value = false }
}
onMounted(load)
</script>
<style scoped>
.resource-section { margin-top: 32px; }
h2 { font-size: 18px; font-weight: 600; }
p { color: var(--yc-color-text-secondary); line-height: 1.6; max-width: 72ch; }
.resource-filters { display: flex; flex-wrap: wrap; gap: 12px; margin: 16px 0; }
@media (max-width: 767px) { .resource-filters .el-input, .resource-filters .el-select { width: 100% !important; } }
</style>
