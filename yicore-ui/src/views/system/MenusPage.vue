<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <SystemPage title="菜单管理" description="设置导航分组与显示顺序。页面权限与注册能力绑定，隐藏菜单不会撤销接口权限。" :loading="loading" :error="error" @refresh="load">
    <template #actions><ElButton v-if="canManage" type="primary" @click="open()">新增菜单</ElButton></template>
    <ArtTable row-key="id" :loading="loading" :data="rows" default-expand-all empty-text="暂无菜单" :columns="[
        { prop: 'name', label: '菜单名称', minWidth: 220, mobileRole: 'title' },
        { prop: 'code', label: '编码', minWidth: 200, showOverflowTooltip: true },
        { label: '类型', width: 90, useSlot: true, slotName: 'cell2', mobileRole: 'badge' },
        { prop: 'permission', label: '所需权限', minWidth: 200 },
        { prop: 'order', label: '排序', width: 80 },
        { label: '状态', width: 150, useSlot: true, slotName: 'cell5', mobileRole: 'badge' },
        { visible: canManage, label: '操作', width: 130, fixed: 'right', useSlot: true, slotName: 'cell6', mobileRole: 'operation' }
      ]">
      <template #cell2="{ row }">{{ types[row.type as keyof typeof types] }}</template>
      <template #cell5="{ row }"><ElTag :type="row.enabled ? 'success' : 'info'" size="small">{{ row.enabled ? '启用' : '停用' }}</ElTag><ElTag v-if="!row.visible" type="info" size="small">隐藏</ElTag></template>
      <template #cell6="{ row }"><ElButton link type="primary" @click="open(row as SystemMenu)">编辑</ElButton><ElButton link type="danger" :disabled="busy || row.children.length > 0" @click="remove(row as SystemMenu)">删除</ElButton></template>
    </ArtTable>
  </SystemPage>
  <ElDrawer v-model="visible" :title="editing ? '编辑菜单' : '新增菜单'" size="min(100vw, 540px)" :close-on-click-modal="false" :before-close="closeDrawer" destroy-on-close>
    <ElAlert v-if="formError" :title="formError" type="error" :closable="false" style="margin-bottom: 16px" />
    <ElForm ref="formRef" :model="form" label-position="top" :disabled="busy" @submit.prevent="save">
      <ElFormItem label="菜单名称" prop="name" :rules="[{ required: true, message: '请输入菜单名称' }]"><ElInput v-model="form.name" maxlength="128" /></ElFormItem>
      <ElFormItem label="稳定编码" prop="code" :rules="[{ required: true, pattern: /^[a-zA-Z][a-zA-Z0-9:_-]{0,127}$/, message: '以字母开头，可包含字母、数字、冒号、下划线和短横线' }]"><ElInput v-model="form.code" maxlength="128" /></ElFormItem>
      <ElFormItem label="类型"><ElRadioGroup v-model="form.type" @change="typeChanged"><ElRadioButton value="DIRECTORY">目录</ElRadioButton><ElRadioButton value="PAGE">页面</ElRadioButton><ElRadioButton value="ACTION">操作项</ElRadioButton></ElRadioGroup></ElFormItem>
      <ElFormItem label="父菜单"><ElTreeSelect v-model="form.parentId" :data="parentOptions" :props="{ label: 'name', disabled: 'disabled' }" node-key="id" check-strictly clearable placeholder="顶级菜单" style="width: 100%" /></ElFormItem>
      <ElFormItem v-if="form.type === 'PAGE'" label="页面" prop="componentKey" :rules="[{ required: true, message: '请选择页面' }]"><ElSelect v-model="form.componentKey" placeholder="选择已注册页面" style="width: 100%" @change="pageChanged"><ElOption v-for="(page, key) in registeredPages" :key="key" :value="key" :label="page.title" /></ElSelect></ElFormItem>
      <ElFormItem label="所需权限"><ElSelect v-model="form.permission" :disabled="form.type === 'PAGE'" clearable filterable placeholder="目录可不绑定权限" style="width: 100%"><ElOption v-for="p in permissions" :key="p.code" :label="`${p.name} · ${p.code}`" :value="p.code" /></ElSelect></ElFormItem>
      <ElFormItem label="排序"><ElInputNumber v-model="form.order" :min="-99999" :max="99999" /></ElFormItem>
      <ElFormItem label="显示与状态"><ElSwitch v-model="form.visible" active-text="导航可见" /><ElSwitch v-model="form.enabled" active-text="启用" style="margin-left: 24px" /></ElFormItem>
      <ElButton v-if="canManage" native-type="submit" type="primary" :loading="busy">保存菜单</ElButton>
    </ElForm>
  </ElDrawer>
</template>
<script setup lang="ts">
import ArtTable from '@/components/ArtTable.vue'
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance } from 'element-plus'
import { deleteMenu, fetchMenus, fetchPermissions, saveMenu, type MenuRequest, type SystemMenu, type SystemPermission } from '@/api/system'
import { registeredPage, registeredPages } from '@/router/pages'
import { useUserStore } from '@/store/modules/user'
import SystemPage from './SystemPage.vue'
const user = useUserStore()
const canManage = computed(() => user.hasPermission('system:menu:manage'))
const rows = ref<SystemMenu[]>([])
const permissions = ref<SystemPermission[]>([])
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const formError = ref('')
const visible = ref(false)
const editing = ref<SystemMenu>()
const formRef = ref<FormInstance>()
const types = { DIRECTORY: '目录', PAGE: '页面', ACTION: '操作项' }
const form = reactive<MenuRequest>({ parentId: null, code: '', name: '', type: 'PAGE', componentKey: null, icon: '', order: 0, visible: true, enabled: true, permission: null })
interface ParentOption extends SystemMenu { disabled: boolean; children: ParentOption[] }
const parentOptions = computed(() => {
  function options(nodes: SystemMenu[], blocked = false): ParentOption[] {
    return nodes.map(node => {
      const selfOrChild = blocked || node.id === editing.value?.id
      return { ...node, disabled: selfOrChild || node.type === 'ACTION' || node.type === 'PAGE' && form.type !== 'ACTION', children: options(node.children, selfOrChild) }
    })
  }
  return options(rows.value)
})
async function load() {
  loading.value = true; error.value = ''
  try { [rows.value, permissions.value] = await Promise.all([fetchMenus(), fetchPermissions()]) }
  catch { error.value = '菜单或权限加载失败，请刷新重试。' }
  finally { loading.value = false }
}
function open(row?: SystemMenu) {
  editing.value = row; formError.value = ''
  Object.assign(form, { parentId: row?.parentId || null, code: row?.code || '', name: row?.name || '', type: row?.type || 'PAGE', componentKey: row?.componentKey || null, icon: row?.icon || '', order: row?.order || 0, visible: row?.visible ?? true, enabled: row?.enabled ?? true, permission: row?.permission || null, revision: row?.revision })
  visible.value = true
}
function typeChanged() { form.componentKey = null; form.permission = null }
function pageChanged() { form.permission = registeredPage(form.componentKey)?.permission || null }
function closeDrawer(done: () => void) { if (!busy.value) done() }
async function save() {
  if (busy.value || !canManage.value || !await formRef.value?.validate().catch(() => false)) return
  busy.value = true; formError.value = ''
  try { await saveMenu(editing.value?.id, { ...form, parentId: form.parentId || null, permission: form.permission || null }); visible.value = false; ElMessage.success('菜单已保存'); await user.loadSession(); await load() }
  catch (e: unknown) { formError.value = e instanceof Error ? e.message : '菜单保存失败，请重试。' }
  finally { busy.value = false }
}
async function remove(row: SystemMenu) {
  if (busy.value || !canManage.value) return
  if (!await ElMessageBox.confirm(`删除菜单“${row.name}”？此操作不删除页面及其操作权限。`, '删除菜单', { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }).then(() => true).catch(() => false)) return
  busy.value = true
  try { await deleteMenu(row.id, row.revision); await user.loadSession(); await load() }
  catch (e: unknown) { error.value = e instanceof Error ? e.message : '菜单删除失败。' }
  finally { busy.value = false }
}
onMounted(load)
</script>
