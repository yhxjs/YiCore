<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <SystemPage title="资源授权" description="角色的操作权限决定能做什么，资源授权决定可以操作哪些流程、脚本和数据源。" :loading="loading" :error="error" @refresh="load">
    <template #actions>
      <ElSelect v-model="roleId" :disabled="busy || visible" filterable remote :remote-method="searchRoles" :loading="roleLoading" placeholder="搜索并选择角色" aria-label="授权角色" style="width: 220px" @change="loadGrants"><ElOption v-for="role in roles" :key="role.id" :label="user.session?.superAdmin ? `${tenants.find(t => t.id === role.tenantId)?.name || role.tenantId} · ${role.name}` : role.name" :value="role.id" /></ElSelect>
      <ElButton type="primary" :disabled="!selectedRole || loading" @click="open()">新增资源授权</ElButton>
    </template>
    <p v-if="roleTotal > 50" class="help">找到 {{ roleTotal }} 个角色，请输入更具体的名称或编码筛选。</p>
    <ElEmpty v-if="!roleId" description="先选择需要授权的角色" />
    <ArtTable v-else :loading="loading" :data="grants" empty-text="尚未配置资源授权；资源创建者拥有自己的资源范围" :columns="[
        { label: '资源类型', width: 130, useSlot: true, slotName: 'cell0' },
        { prop: 'resourceId', label: '资源标识', minWidth: 190, mobileRole: 'title' },
        { label: '允许操作', minWidth: 340, useSlot: true, slotName: 'cell2' },
        { label: '操作', width: 150, useSlot: true, slotName: 'cell3', mobileRole: 'operation' }
      ]">
      <template #cell0="{ row }">{{ typeNames[row.type as ResourceType] }}</template>
      <template #cell2="{ row }"><ElTag v-for="code in row.permissions" :key="code" size="small" effect="plain">{{ permissionName(code) }}</ElTag></template>
      <template #cell3="{ row }"><ElButton link type="primary" @click="open(row as ResourceGrant)">调整授权</ElButton><ElButton link type="danger" :disabled="busy" @click="remove(row as ResourceGrant)">撤销</ElButton></template>
    </ArtTable>
  </SystemPage>
  <ElDrawer v-model="visible" title="配置资源授权" size="min(100vw, 560px)" :close-on-click-modal="false" :before-close="closeDrawer" destroy-on-close>
    <p>授权角色：{{ selectedRole?.name }}</p>
    <ElAlert v-if="formError" :title="formError" type="error" :closable="false" style="margin-bottom: 16px" />
    <ElForm label-position="top" :disabled="busy" @submit.prevent="save">
      <ElFormItem label="资源类型"><ElSelect v-model="type" placeholder="选择资源类型" :disabled="editing" style="width: 100%" @change="changeType"><ElOption v-for="(name, key) in typeNames" :key="key" :label="name" :value="key" /></ElSelect></ElFormItem>
      <ElFormItem label="具体资源"><ElSelect v-model="resourceId" :disabled="editing" filterable remote :remote-method="searchResources" :loading="searching" placeholder="按名称搜索资源" style="width: 100%"><ElOption v-if="editing" :label="resourceId" :value="resourceId" /><ElOption v-for="item in candidates" :key="item.id" :label="`${item.name} · ${item.id}`" :value="item.id" /></ElSelect></ElFormItem>
      <p v-if="candidateTotal > 50" class="help">找到 {{ candidateTotal }} 项资源，请输入更具体的名称筛选。</p>
      <ElFormItem label="允许操作"><ElCheckboxGroup v-model="selectedPermissions" class="permission-options"><ElCheckbox v-for="p in possiblePermissions" :key="p.code" :value="p.code">{{ p.name }}</ElCheckbox></ElCheckboxGroup></ElFormItem>
      <p class="help">这里只列出该角色已有的操作权限。服务端会再次校验您的资源授权范围。</p>
      <ElButton type="primary" native-type="submit" :loading="busy" :disabled="!resourceId">保存授权</ElButton>
    </ElForm>
  </ElDrawer>
</template>
<script setup lang="ts">
import ArtTable from '@/components/ArtTable.vue'
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { fetchPermissions, fetchResourceCandidates, fetchResourceGrants, fetchRoles, fetchTenants, type Tenant, saveResourceGrant, type ResourceGrant, type ResourceItem, type ResourceType, type SystemPermission, type SystemRole } from '@/api/system'
import { useUserStore } from '@/store/modules/user'
import SystemPage from './SystemPage.vue'
const user = useUserStore()
const typeNames = { FLOW: '规则流程', SCRIPT: '脚本', COMPONENT: '业务组件', CONNECTION: '数据连接', OPERATION: '数据操作', CONSUMER: '业务接入' }
const roles = ref<SystemRole[]>([])
const roleLoading = ref(false), roleTotal = ref(0)
let roleSequence = 0, loadSequence = 0
const tenants = ref<Tenant[]>([])
const permissions = ref<SystemPermission[]>([])
const roleId = ref('')
const grants = ref<ResourceGrant[]>([])
const selectedRole = computed(() => roles.value.find(r => r.id === roleId.value))
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const formError = ref('')
const visible = ref(false)
const editing = ref(false)
const type = ref<ResourceType>('FLOW')
const resourceId = ref('')
const selectedPermissions = ref<string[]>([])
const candidates = ref<ResourceItem[]>([])
const candidateTotal = ref(0)
const searching = ref(false)
let searchSequence = 0
let grantSequence = 0
const permissionName = (code: string) => permissions.value.find(p => p.code === code)?.name || code
const possiblePermissions = computed(() => permissions.value.filter(p => {
  if (!selectedRole.value?.permissions.includes(p.code) || !user.hasPermission(p.code)) return false
  if (type.value === 'FLOW') return ['flow', 'trace', 'metrics', 'job'].includes(p.category) && p.code !== 'flow:create'
  return p.category === ({ SCRIPT: 'script', DATASOURCE: 'datasource', COMPONENT: 'component', CONNECTION: 'connection', OPERATION: 'datasource', CONSUMER: 'interaction' }[type.value])
}))
async function load() {
  const sequence = ++loadSequence
  loading.value = true; error.value = ''
  try {
    const [permissionList, tenantList] = await Promise.all([fetchPermissions(), fetchTenants(), searchRoles('', true)])
    if (sequence !== loadSequence) return
    permissions.value = permissionList; tenants.value = tenantList; await loadGrants()
  }
  catch { if (sequence === loadSequence) error.value = '授权信息加载失败，请刷新重试。' }
  finally { if (sequence === loadSequence) loading.value = false }
}
async function searchRoles(keyword: string, refreshSelected = false) {
  const sequence = ++roleSequence, selectedId = roleId.value
  roleLoading.value = true
  try {
    const [page, selected] = await Promise.all([
      fetchRoles({ keyword, current: 1, size: 50 }),
      refreshSelected && selectedId ? fetchRoles({ ids: selectedId, current: 1, size: 1 }) : Promise.resolve(undefined)
    ])
    if (sequence !== roleSequence) return
    const retained = selectedId === roleId.value && selected ? selected.list : selectedRole.value ? [selectedRole.value] : []
    roles.value = [...new Map([...retained, ...page.list].map(role => [role.id, role])).values()]
    roleTotal.value = page.total
  } catch (failure) {
    if (sequence === roleSequence) error.value = '角色搜索失败，请重试。'
    if (refreshSelected) throw failure
  }
  finally { if (sequence === roleSequence) roleLoading.value = false }
}
async function loadGrants() {
  const sequence = ++grantSequence
  grants.value = []; error.value = ''
  if (!roleId.value) return
  loading.value = true
  try { const result = await fetchResourceGrants(roleId.value); if (sequence === grantSequence) grants.value = result }
  catch (e: unknown) { if (sequence === grantSequence) error.value = e instanceof Error ? e.message : '授权加载失败。' }
  finally { if (sequence === grantSequence) loading.value = false }
}
function open(row?: ResourceGrant) {
  editing.value = !!row; type.value = row?.type || 'FLOW'; resourceId.value = row?.resourceId || ''
  selectedPermissions.value = [...(row?.permissions || [])]; formError.value = ''; visible.value = true
  if (!row) void searchResources('')
}
function changeType() { resourceId.value = ''; selectedPermissions.value = []; void searchResources('') }
async function searchResources(keyword: string) {
  const sequence = ++searchSequence
  searching.value = true
  try { const page = await fetchResourceCandidates(type.value, keyword, 1, selectedRole.value?.tenantId); if (sequence === searchSequence) { candidates.value = page.list; candidateTotal.value = page.total } }
  catch { if (sequence === searchSequence) { candidates.value = []; formError.value = '资源搜索失败，请重试。' } }
  finally { if (sequence === searchSequence) searching.value = false }
}
function closeDrawer(done: () => void) { if (!busy.value) done() }
async function save() {
  if (busy.value || !selectedRole.value || !resourceId.value) return
  busy.value = true; formError.value = ''
  try { await saveResourceGrant(roleId.value, type.value, resourceId.value, selectedPermissions.value, selectedRole.value.revision); visible.value = false; ElMessage.success('资源授权已更新'); await load(); await user.loadSession() }
  catch (e: unknown) { formError.value = e instanceof Error ? e.message : '授权保存失败，请刷新后重试。' }
  finally { busy.value = false }
}
async function remove(row: ResourceGrant) {
  if (busy.value || !selectedRole.value) return
  if (!await ElMessageBox.confirm('撤销这个角色对此资源的全部显式授权？', '撤销授权', { type: 'warning', confirmButtonText: '撤销', cancelButtonText: '取消' }).then(() => true).catch(() => false)) return
  busy.value = true
  try { await saveResourceGrant(roleId.value, row.type, row.resourceId, [], selectedRole.value.revision); await load(); await user.loadSession() }
  catch (e: unknown) { error.value = e instanceof Error ? e.message : '撤销失败，请重试。' }
  finally { busy.value = false }
}
onMounted(load)
onBeforeUnmount(() => { ++roleSequence; ++loadSequence; ++grantSequence; ++searchSequence })
</script>
<style scoped>
.permission-options { display: flex; flex-direction: column; align-items: flex-start; }
.help { color: var(--yc-color-text-secondary); line-height: 1.6; }
</style>
