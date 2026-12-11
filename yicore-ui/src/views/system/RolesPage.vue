<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <SystemPage title="角色管理" description="用户通过角色获得菜单和操作权限；具体资源需要单独授权。" :loading="loading" :error="error" @refresh="load">
    <template #actions><ElInput v-model="keyword" placeholder="搜索角色名称或编码" aria-label="搜索角色" maxlength="128" clearable style="width: 240px" @keyup.enter="search" @clear="search" /><ElButton v-if="canManage" type="primary" @click="open()">新增角色</ElButton></template>
    <ArtTable row-key="id" :loading="loading" :data="rows" empty-text="暂无角色" :columns="[
        { prop: 'name', label: '角色', minWidth: 160, mobileRole: 'title' },
        { visible: user.session?.superAdmin, label: '所属租户', minWidth: 160, useSlot: true, slotName: 'cell1' },
        { prop: 'code', label: '编码', minWidth: 180 },
        { prop: 'description', label: '说明', minWidth: 240, mobileRole: 'summary' },
        { label: '状态', width: 95, useSlot: true, slotName: 'cell4', mobileRole: 'badge' },
        { label: '权限数', width: 90, useSlot: true, slotName: 'cell5' },
        { label: '操作', width: 160, fixed: 'right', useSlot: true, slotName: 'cell6', mobileRole: 'operation' }
      ]">
      <template #cell1="{ row }">{{ tenants.find(t => t.id === row.tenantId)?.name }}</template>
      <template #cell4="{ row }"><ElTag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</ElTag></template>
      <template #cell5="{ row }">{{ row.permissions.length }}</template>
      <template #cell6="{ row }">
        <ElButton link type="primary" @click="open(row as SystemRole)">{{ editable(row as SystemRole) ? '编辑授权' : '查看权限' }}</ElButton>
        <ElButton v-if="editable(row as SystemRole)" link type="danger" :disabled="busy" @click="remove(row as SystemRole)">删除</ElButton>
      </template>
    </ArtTable>
    <ElPagination v-model:current-page="current" :page-size="20" :total="total" layout="total, prev, pager, next" @current-change="load" />
  </SystemPage>
  <ElDrawer v-model="visible" :title="editing ? editing.name : '新增角色'" size="min(100vw, 600px)" :close-on-click-modal="false" :before-close="closeDrawer" destroy-on-close @opened="syncTree">
    <ElAlert v-if="formError" :title="formError" type="error" :closable="false" class="form-alert" />
    <ElAlert v-if="readOnly" title="此角色仅可查看。管理员内置角色定义受保护，其他角色需要在自身授权范围内管理。" type="info" :closable="false" class="form-alert" />
    <ElForm ref="formRef" :model="form" label-position="top" :disabled="busy || readOnly" @submit.prevent="save">
      <ElFormItem label="所属租户"><ElSelect v-if="user.session?.superAdmin" v-model="form.tenantId" :disabled="!!editing" placeholder="请选择租户"><ElOption v-for="tenant in tenants" :key="tenant.id" :label="tenant.name" :value="tenant.id" :disabled="!tenant.enabled" /></ElSelect><span v-else>{{ user.session?.tenantName }}</span></ElFormItem>
      <ElFormItem label="角色名称" prop="name" :rules="[{ required: true, message: '请输入角色名称' }]"><ElInput v-model="form.name" maxlength="128" /></ElFormItem>
      <ElFormItem label="角色编码" prop="code" :rules="[{ pattern: /^[A-Z][A-Z0-9_]{1,63}$/, required: true, message: '使用 2–64 位大写字母、数字或下划线，以字母开头' }]"><ElInput v-model="form.code" :disabled="!!editing" placeholder="例如 BUSINESS_REVIEWER" maxlength="64" /></ElFormItem>
      <ElFormItem label="说明"><ElInput v-model="form.description" type="textarea" maxlength="512" :rows="2" /></ElFormItem>
      <ElFormItem label="角色状态"><ElSwitch v-model="form.enabled" active-text="启用" inactive-text="停用" /></ElFormItem>
      <ElFormItem label="菜单与操作权限">
        <ElTree ref="tree" :data="permissionTree" node-key="id" show-checkbox default-expand-all :props="{ label: 'label', disabled: 'disabled' }" :default-checked-keys="form.permissions" class="permission-tree" />
      </ElFormItem>
      <ElButton v-if="!readOnly" native-type="submit" type="primary" :loading="busy">保存角色</ElButton>
    </ElForm>
  </ElDrawer>
</template>
<script setup lang="ts">
import ArtTable from '@/components/ArtTable.vue'
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type ElTree } from 'element-plus'
import { deleteRole, fetchTenants, type Tenant, fetchPermissions, fetchPermissionMenus, fetchRoles, saveRole, type RoleRequest, type SystemPermission, type SystemRole, type SystemMenu } from '@/api/system'
import { buildPermissionTree } from './permission-tree'
import { useUserStore } from '@/store/modules/user'
import SystemPage from './SystemPage.vue'
const user = useUserStore()
const canManage = computed(() => user.hasPermission('system:role:manage'))
const rows = ref<SystemRole[]>([])
const keyword = ref(''), current = ref(1), total = ref(0)
let loadSequence = 0
const tenants = ref<Tenant[]>([])
const permissions = ref<SystemPermission[]>([])
const menus = ref<SystemMenu[]>([])
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const formError = ref('')
const visible = ref(false)
const editing = ref<SystemRole>()
const formRef = ref<FormInstance>()
const tree = ref<InstanceType<typeof ElTree>>()
const form = reactive<RoleRequest>({ code: '', name: '', description: '', enabled: true, tenantId: user.session?.tenantId || '', permissions: [] })
const editable = (row: SystemRole) => canManage.value && !['SUPER_ADMIN', 'TENANT_ADMIN'].includes(row.code) && (user.session?.superAdmin || row.permissions.every(user.hasPermission))
const readOnly = computed(() => !canManage.value || !!editing.value && !editable(editing.value))
const permissionTree = computed(() => buildPermissionTree(menus.value, permissions.value,
  code => !readOnly.value && !busy.value && user.hasPermission(code) && (form.tenantId === '1' || !(/^(system:tenant:|system:menu:|system:login:unlock$)/.test(code)))))
async function load() {
  const sequence = ++loadSequence
  loading.value = true; error.value = ''
  try {
    const [page, permissionList, menuList, tenantList] = await Promise.all([fetchRoles({ keyword: keyword.value, current: current.value, size: 20 }), fetchPermissions(), fetchPermissionMenus(), fetchTenants()])
    if (sequence !== loadSequence) return
    rows.value = page.list; total.value = page.total; permissions.value = permissionList; menus.value = menuList; tenants.value = tenantList
  }
  catch { if (sequence === loadSequence) error.value = '角色或权限加载失败，请刷新重试。' }
  finally { if (sequence === loadSequence) loading.value = false }
}
function search() { current.value = 1; void load() }
function open(row?: SystemRole) {
  editing.value = row; formError.value = ''
  Object.assign(form, { tenantId: row?.tenantId || user.session?.tenantId || '', code: row?.code || '', name: row?.name || '', description: row?.description || '', enabled: row?.enabled ?? true, permissions: [...(row?.permissions || [])], revision: row?.revision })
  visible.value = true
  void syncTree()
}
async function syncTree() { await nextTick(); tree.value?.setCheckedKeys(form.permissions) }
function closeDrawer(done: () => void) { if (!busy.value) done() }
async function save() {
  if (busy.value || readOnly.value || !await formRef.value?.validate().catch(() => false)) return
  const known = new Set(permissions.value.map(p => p.code))
  form.permissions = (tree.value?.getCheckedKeys(true) || []).map(String).filter(code => known.has(code))
  busy.value = true; formError.value = ''
  try { await saveRole(editing.value?.id, form); visible.value = false; ElMessage.success('角色已保存'); await user.loadSession(); await load() }
  catch (e: unknown) { formError.value = e instanceof Error ? e.message : '角色保存失败，请重试。' }
  finally { busy.value = false }
}
async function remove(row: SystemRole) {
  if (busy.value || !editable(row as SystemRole)) return
  if (!await ElMessageBox.confirm(`删除角色“${row.name}”？已分配用户的角色需要先解除关联。`, '删除角色', { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }).then(() => true).catch(() => false)) return
  busy.value = true
  try { await deleteRole(row.id, row.revision); await load() }
  catch (e: unknown) { error.value = e instanceof Error ? e.message : '角色删除失败。' }
  finally { busy.value = false }
}
onMounted(load)
onBeforeUnmount(() => { ++loadSequence })
</script>
<style scoped>
.permission-tree { width: 100%; border: 1px solid var(--yc-color-border); padding: 12px; border-radius: var(--yc-radius-control); }
.form-alert { margin-bottom: 16px; }
</style>
