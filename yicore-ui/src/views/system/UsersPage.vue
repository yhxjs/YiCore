<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <SystemPage title="用户管理" description="分配角色、管理账号状态和登录会话。" :loading="loading" :error="error" @refresh="load">
    <template #actions>
      <ElSelect v-if="user.session?.superAdmin" v-model="tenantFilter" aria-label="筛选租户" placeholder="所有租户" clearable style="width: 180px" @change="search"><ElOption v-for="tenant in tenants" :key="tenant.id" :label="tenant.name" :value="tenant.id" /></ElSelect>
      <ElInput v-model="keyword" placeholder="搜索登录名或姓名" aria-label="搜索用户" clearable style="width: 240px" @keyup.enter="search" @clear="search" />
      <ElButton v-if="canManage" type="primary" @click="open()">新增用户</ElButton>
    </template>
    <ArtTable row-key="id" :loading="loading" :data="rows" empty-text="暂无用户" :columns="[
        { prop: 'tenantName', label: '所属租户', minWidth: 150 },
        { prop: 'username', label: '登录名', minWidth: 150, mobileRole: 'title' },
        { prop: 'displayName', label: '姓名', minWidth: 130 },
        { label: '角色', minWidth: 210, useSlot: true, slotName: 'cell3' },
        { label: '状态', minWidth: 140, useSlot: true, slotName: 'cell4', mobileRole: 'badge' },
        { visible: canManage, label: '操作', width: 300, fixed: isMobile ? false : 'right', useSlot: true, slotName: 'cell5', mobileRole: 'operation' }
      ]">
      <template #cell3="{ row }"><ElTag v-for="id in row.roleIds" :key="id" size="small" effect="plain">{{ roles.find(r => r.id === id)?.name || id }}</ElTag><span v-if="!row.roleIds.length">未分配</span></template>
      <template #cell4="{ row }"><ElTag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</ElTag><ElTag v-if="row.mustChangePassword" type="warning" size="small">待改密</ElTag></template>
      <template #cell5="{ row }">
        <ElButton link type="primary" @click="open(row as SystemUser)">编辑</ElButton>
        <ElButton link type="primary" @click="openReset(row as SystemUser)">重置密码</ElButton>
        <ElButton link :disabled="busy" @click="revoke(row as SystemUser)">撤销会话</ElButton>
        <ElButton link type="danger" :disabled="busy" @click="remove(row as SystemUser)">删除</ElButton>
      </template>
    </ArtTable>
    <ElPagination v-model:current-page="current" :page-size="20" :total="total" layout="total, prev, pager, next" @current-change="load" />
  </SystemPage>
  <ElDrawer v-model="visible" :title="editing ? '编辑用户' : '新增用户'" size="min(100vw, 500px)" :close-on-click-modal="false" :before-close="closeDrawer" destroy-on-close @closed="form.password = ''">
    <ElAlert v-if="formError" :title="formError" type="error" :closable="false" class="form-alert" />
    <ElForm ref="formRef" :model="form" label-position="top" :disabled="busy" @submit.prevent="save">
      <ElFormItem label="所属租户"><ElSelect v-if="user.session?.superAdmin" v-model="form.tenantId" style="width: 100%" @change="changeTenant" placeholder="请选择租户"><ElOption v-for="tenant in tenants" :key="tenant.id" :label="tenant.name" :value="tenant.id" :disabled="!tenant.enabled" /></ElSelect><span v-else>{{ user.session?.tenantName }}</span></ElFormItem>
      <ElFormItem label="登录名" prop="username" :rules="[{ required: true, message: '请输入登录名' }]"><ElInput v-model="form.username" :disabled="!!editing" maxlength="64" autocomplete="off" /></ElFormItem>
      <ElFormItem label="姓名" prop="displayName" :rules="[{ required: true, message: '请输入姓名' }]"><ElInput v-model="form.displayName" maxlength="128" /></ElFormItem>
      <ElFormItem v-if="!editing" label="初始密码" prop="password" :rules="[{ required: true, min: 12, message: '密码至少需要 12 个字符' }]"><ElInput v-model="form.password" type="password" show-password autocomplete="new-password" maxlength="72" /></ElFormItem>
      <ElFormItem label="角色"><ElSelect v-model="form.roleIds" multiple filterable remote :remote-method="searchRoles" :loading="roleLoading" :disabled="!form.tenantId" placeholder="按角色名称或编码搜索" style="width: 100%"><ElOption v-for="role in roleOptions" :key="role.id" :label="role.name + (role.enabled ? '' : '（停用）')" :value="role.id" :disabled="!canAssign(role)" /></ElSelect></ElFormItem>
      <p v-if="roleTotal > 50" class="form-help">找到 {{ roleTotal }} 个角色，请输入更具体的名称或编码筛选。</p>
      <ElFormItem label="账号状态"><ElSwitch v-model="form.enabled" active-text="启用" inactive-text="停用" /></ElFormItem>
      <p class="form-help">新用户首次登录需要修改密码。修改账号或角色会撤销该用户的现有会话。</p>
      <ElButton v-if="canManage" native-type="submit" type="primary" :loading="busy">保存用户</ElButton>
    </ElForm>
  </ElDrawer>
  <ElDialog v-model="resetVisible" title="重置用户密码" width="min(480px, 94vw)" :close-on-click-modal="false" :before-close="closeDrawer" @closed="resetPassword = ''">
    <p>为 {{ resetTarget?.displayName }} 设置临时密码。当前会话将被撤销，下次登录需要再次改密。</p>
    <ElInput v-model="resetPassword" type="password" show-password autocomplete="new-password" aria-label="临时密码" placeholder="至少 12 个字符" />
    <ElAlert v-if="formError" :title="formError" type="error" :closable="false" class="form-alert" />
    <template #footer><ElButton :disabled="busy" @click="resetVisible = false">取消</ElButton><ElButton v-if="canManage" type="primary" :loading="busy" @click="reset">确认重置</ElButton></template>
  </ElDialog>
</template>
<script setup lang="ts">
import ArtTable from '@/components/ArtTable.vue'
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { useMediaQuery } from '@vueuse/core'
import { ElMessage, ElMessageBox, type FormInstance } from 'element-plus'
import { deleteUser, fetchRoles, fetchUsers, fetchTenants, type Tenant, resetUserPassword, revokeUserSessions, saveUser, type SystemRole, type SystemUser, type UserRequest } from '@/api/system'
import { useUserStore } from '@/store/modules/user'
import SystemPage from './SystemPage.vue'
const user = useUserStore()
const route = useRoute()
const tenantFilter = ref(typeof route.query.tenantId === 'string' ? route.query.tenantId : '')
const tenants = ref<Tenant[]>([])
const isMobile = useMediaQuery('(max-width: 767px)')
const canManage = computed(() => user.hasPermission('system:user:manage'))
const rows = ref<SystemUser[]>([])
const roles = ref<SystemRole[]>([])
const roleOptions = ref<SystemRole[]>([]), roleLoading = ref(false), roleTotal = ref(0)
let roleSequence = 0
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const keyword = ref('')
const current = ref(1)
const total = ref(0)
const visible = ref(false)
const editing = ref<SystemUser>()
const form = reactive<UserRequest>({ username: '', displayName: '', enabled: true, password: '', roleIds: [] })
const formRef = ref<FormInstance>()
const formError = ref('')
const resetVisible = ref(false)
const resetTarget = ref<SystemUser>()
const resetPassword = ref('')
let loadSequence = 0
async function load() {
  const sequence = ++loadSequence
  loading.value = true; error.value = ''
  try {
    const [page, tenantList] = await Promise.all([fetchUsers({ keyword: keyword.value, current: current.value, size: 20, tenantId: tenantFilter.value || undefined }), fetchTenants()])
    if (sequence !== loadSequence) return
    // Only resolve labels referenced by the current user page; never enumerate the role catalog.
    const ids = [...new Set(page.list.flatMap(row => row.roleIds))], roleList: SystemRole[] = []
    for (let start = 0; start < ids.length; start += 100) {
      const rolePage = await fetchRoles({ ids: ids.slice(start, start + 100).join(','), current: 1, size: 100 })
      if (sequence !== loadSequence) return
      roleList.push(...rolePage.list)
    }
    if (sequence !== loadSequence) return
    rows.value = page.list; total.value = page.total; roles.value = roleList; tenants.value = tenantList
  } catch { if (sequence === loadSequence) error.value = '用户加载失败，请刷新重试。' }
  finally { if (sequence === loadSequence) loading.value = false }
}
function search() { current.value = 1; void load() }
async function searchRoles(keyword: string) {
  const sequence = ++roleSequence, tenantId = form.tenantId
  if (!tenantId || !visible.value) { roleLoading.value = false; return }
  roleLoading.value = true
  try {
    const page = await fetchRoles({ tenantId, keyword, current: 1, size: 50 })
    if (sequence !== roleSequence) return
    const selected = roleOptions.value.filter(role => form.roleIds.includes(role.id))
    roleOptions.value = [...new Map([...selected, ...page.list].map(role => [role.id, role])).values()]
    roleTotal.value = page.total
  } catch { if (sequence === roleSequence) formError.value = '角色搜索失败，请重试。' }
  finally { if (sequence === roleSequence) roleLoading.value = false }
}
function changeTenant() { form.roleIds = []; roleOptions.value = []; roleTotal.value = 0; void searchRoles('') }
watch(visible, value => { if (!value) { ++roleSequence; roleLoading.value = false } })
function canAssign(role: SystemRole) { return user.session?.superAdmin || role.code !== 'SUPER_ADMIN' && role.permissions.every(user.hasPermission) }
function open(row?: SystemUser) {
  editing.value = row; formError.value = ''
  Object.assign(form, { username: row?.username || '', displayName: row?.displayName || '', enabled: row?.enabled ?? true, roleIds: [...(row?.roleIds || [])], password: '', revision: row?.revision, tenantId: row?.tenantId || tenantFilter.value || user.session?.tenantId })
  visible.value = true
  roleOptions.value = roles.value.filter(role => role.tenantId === form.tenantId && form.roleIds.includes(role.id))
  roleTotal.value = 0
  void searchRoles('')
}
function closeDrawer(done: () => void) { if (!busy.value) done() }
async function save() {
  if (busy.value || !canManage.value || !await formRef.value?.validate().catch(() => false)) return
  busy.value = true; formError.value = ''
  try { await saveUser(editing.value?.id, form); visible.value = false; ElMessage.success('用户已保存'); await load(); await user.loadSession() }
  catch (e: unknown) { formError.value = e instanceof Error ? e.message : '保存失败，请刷新后重试。' }
  finally { busy.value = false }
}
function openReset(row: SystemUser) { resetTarget.value = row; resetPassword.value = ''; formError.value = ''; resetVisible.value = true }
async function reset() {
  if (busy.value || !resetTarget.value || !canManage.value) return
  if (resetPassword.value.length < 12) { formError.value = '临时密码至少需要 12 个字符。'; return }
  busy.value = true; formError.value = ''
  try { await resetUserPassword(resetTarget.value.id, resetPassword.value, resetTarget.value.revision); resetVisible.value = false; ElMessage.success('密码已重置'); await load() }
  catch (e: unknown) { formError.value = e instanceof Error ? e.message : '重置失败，请重试。' }
  finally { busy.value = false }
}
async function remove(row: SystemUser) {
  if (!await ElMessageBox.confirm(`删除用户“${row.displayName}”？历史记录将保留，登录会话将被撤销。`, '删除用户', { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }).then(() => true).catch(() => false)) return
  await act(() => deleteUser(row.id, row.revision))
}
async function revoke(row: SystemUser) {
  if (!await ElMessageBox.confirm(`撤销“${row.displayName}”的全部登录会话？`, '撤销会话', { confirmButtonText: '撤销', cancelButtonText: '取消' }).then(() => true).catch(() => false)) return
  await act(() => revokeUserSessions(row.id, row.revision))
}
async function act(action: () => Promise<void>) {
  if (busy.value || !canManage.value) return
  busy.value = true
  try { await action(); ElMessage.success('操作已完成'); await load() }
  catch (e: unknown) { error.value = e instanceof Error ? e.message : '操作失败，请重试。' }
  finally { busy.value = false }
}
onMounted(load)
onBeforeUnmount(() => { ++loadSequence; ++roleSequence })
</script>
<style scoped>
.form-help { color: var(--yc-color-text-secondary); line-height: 1.6; }
.form-alert { margin: 16px 0; }
</style>
