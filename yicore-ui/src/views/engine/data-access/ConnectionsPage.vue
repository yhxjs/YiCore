<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <section class="data-page">
    <header><div><h1>数据连接</h1><p>管理外部系统的连接与凭证，供已授权的数据操作使用。</p></div><div class="toolbar">
      <ElInput v-model="keyword" aria-label="搜索连接" placeholder="搜索连接名称" clearable @keyup.enter="search" @clear="search" />
      <ElButton :loading="loading" @click="load">刷新</ElButton><ElButton v-if="user.hasPermission('connection:manage')" type="primary" @click="open()">新建连接</ElButton>
    </div></header>
    <ElAlert v-if="error" :title="error" type="error" :closable="false" role="alert" />
    <div class="list-panel"><ArtTable row-key="id" :loading="loading" :data="rows" empty-text="暂无可访问的连接。新建连接或联系管理员授权。" :columns="[
        { prop: 'name', label: '连接名称', minWidth: 170, mobileRole: 'title' },
        { prop: 'type', label: '类型', width: 100, mobileRole: 'badge' },
        { prop: 'environment', label: '环境', minWidth: 100 },
        { label: '状态', width: 100, useSlot: true, slotName: 'cell3', mobileRole: 'badge' },
        { label: '操作', minWidth: 180, useSlot: true, slotName: 'cell4', mobileRole: 'operation' }
      ]">
      <template #cell3="{ row }"><ElTag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</ElTag></template>
      <template #cell4="{ row }"><ElButton link type="primary" @click="open(row as Connection)">查看与配置</ElButton><ElButton v-if="can(row as Connection, 'connection:manage')" link type="primary" @click="openMappings(row as Connection)">环境绑定</ElButton><ElButton v-if="can(row as Connection, 'connection:test')" link :disabled="!!testing" :loading="testing === row.id" @click="test(row as Connection)">测试连接</ElButton></template>
    </ArtTable><ElPagination v-model:current-page="current" :page-size="30" :total="total" layout="total, prev, pager, next" @current-change="load" /></div>
    <ElDrawer v-model="visible" :title="selected ? '数据连接配置' : '新建连接'" size="min(640px, 100vw)" :before-close="beforeClose" :close-on-click-modal="false">
      <ElAlert v-if="formError" :title="formError" type="error" :closable="false" role="alert" />
      <ElForm :disabled="busy || !editable" label-position="top" @submit.prevent="save">
        <ElFormItem label="连接名称" required><ElInput v-model="form.name" aria-label="连接名称" maxlength="128" placeholder="例如：客户数据库" /></ElFormItem>
        <div class="two-columns"><ElFormItem label="连接类型"><ElSelect v-model="form.type" aria-label="连接类型" placeholder="选择连接类型" :disabled="!!selected" @change="changeType"><ElOption label="HTTP API" value="HTTP" /><ElOption label="MySQL" value="MYSQL" /></ElSelect></ElFormItem><ElFormItem label="环境标识"><ElInput v-model="form.environment" aria-label="环境标识" placeholder="default" /></ElFormItem></div>
        <template v-if="form.type === 'HTTP'"><ElFormItem label="基础地址" required><ElInput v-model="baseUrl" aria-label="基础地址" placeholder="https://api.example.com" /></ElFormItem><p class="help">路径和查询参数在数据操作中配置。请求会遵循平台出站访问策略。</p></template>
        <template v-else><ElFormItem label="数据库主机" required><ElInput v-model="host" aria-label="数据库主机" placeholder="db.example.com" /></ElFormItem><div class="two-columns"><ElFormItem label="端口"><ElInputNumber v-model="port" aria-label="数据库端口" :min="1" :max="65535" /></ElFormItem><ElFormItem label="数据库名" required><ElInput v-model="database" aria-label="数据库名" /></ElFormItem></div><ElFormItem label="用户名" required><ElInput v-model="username" aria-label="数据库用户名" autocomplete="off" /></ElFormItem><ElFormItem label="TLS"><ElSelect v-model="sslMode" aria-label="TLS 模式" placeholder="选择 TLS 模式"><ElOption label="校验证书及主机名（推荐）" value="VERIFY_IDENTITY" /><ElOption label="要求加密" value="REQUIRED" /><ElOption label="关闭加密" value="DISABLED" /></ElSelect></ElFormItem></template>
        <p v-if="selected?.hasCredentials" class="help">此连接已保存凭证。勾选更新后会替换原凭证。</p>
        <ElCheckbox v-if="selected" v-model="replaceCredentials">更新凭证</ElCheckbox>
        <template v-if="!selected || replaceCredentials">
          <ElFormItem v-if="form.type === 'MYSQL'" label="密码"><ElInput v-model="password" aria-label="数据库密码" type="password" show-password autocomplete="new-password" placeholder="填写密码；留空将使用空密码" /></ElFormItem>
          <template v-else><h2>私有请求头</h2><div v-for="(entry, index) in headers" :key="index" class="header-row"><ElInput v-model="entry.name" :aria-label="`请求头名称 ${index + 1}`" placeholder="Authorization" /><ElInput v-model="entry.value" :aria-label="`请求头内容 ${index + 1}`" type="password" show-password placeholder="填写完整请求头值" /><ElButton :aria-label="`删除请求头 ${index + 1}`" @click="headers.splice(index, 1)">删除</ElButton></div><ElButton :disabled="headers.length >= 20" @click="headers.push({ name: '', value: '' })">添加请求头</ElButton><p class="help">请求头加密保存，重新打开时不会显示原值。提交空列表会清除原请求头。</p></template>
        </template>
        <ElFormItem label="连接状态"><ElSwitch v-model="form.enabled" active-text="启用" inactive-text="停用" /></ElFormItem>
      </ElForm>
      <template #footer><ElButton :disabled="busy" @click="beforeClose(() => visible = false)">关闭</ElButton><ElButton v-if="editable" type="primary" :loading="busy" @click="save">保存连接</ElButton></template>
    </ElDrawer>
    <ElDialog v-model="mappingVisible" title="环境连接绑定" width="min(560px, calc(100vw - 32px))" :close-on-click-modal="false">
      <ElAlert v-if="mappingError" :title="mappingError" type="error" :closable="false" show-icon />
      <p v-if="mappingSource" class="help">源连接：{{ mappingSource.name }} · {{ mappingSource.type }}。生产环境沿用原连接。</p>
      <ElForm label-position="top" :disabled="mappingBusy">
        <ElFormItem label="开发环境"><div class="mapping-row"><ElSelect v-model="mappingTargets.development" clearable placeholder="选择同类型开发连接"><ElOption v-for="target in mappingOptions" :key="target.id" :label="target.name" :value="target.id" :disabled="!target.enabled" /></ElSelect><ElButton type="primary" :loading="mappingSaving === 'development'" @click="saveMapping('development')">保存</ElButton><ElButton v-if="mappingTargets.development" :loading="mappingSaving === 'development'" @click="deleteMapping('development')">移除</ElButton></div></ElFormItem>
        <ElFormItem label="测试环境"><div class="mapping-row"><ElSelect v-model="mappingTargets.test" clearable placeholder="选择同类型测试连接"><ElOption v-for="target in mappingOptions" :key="target.id" :label="target.name" :value="target.id" :disabled="!target.enabled" /></ElSelect><ElButton type="primary" :loading="mappingSaving === 'test'" @click="saveMapping('test')">保存</ElButton><ElButton v-if="mappingTargets.test" :loading="mappingSaving === 'test'" @click="deleteMapping('test')">移除</ElButton></div></ElFormItem>
        <ElFormItem label="生产环境"><div class="mapping-row"><ElSelect v-model="mappingTargets.production" clearable placeholder="选择同类型生产连接"><ElOption v-for="target in mappingOptions" :key="target.id" :label="target.name" :value="target.id" :disabled="!target.enabled" /></ElSelect><ElButton type="primary" :loading="mappingSaving === 'production'" @click="saveMapping('production')">保存</ElButton><ElButton v-if="mappingTargets.production" :loading="mappingSaving === 'production'" @click="deleteMapping('production')">移除</ElButton></div></ElFormItem>
      </ElForm>
      <template #footer><ElButton :disabled="mappingBusy" @click="mappingVisible = false">关闭</ElButton></template>
    </ElDialog>
  </section>
</template>
<script setup lang="ts">
import ArtTable from '@/components/ArtTable.vue'
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useUserStore } from '@/store/modules/user'
import { useUnsavedChangesGuard } from '@/hooks/core/useUnsavedChangesGuard'
import { fetchConnections, fetchConnection, saveConnection, testConnection, fetchEnvironmentConnectionMappings, fetchEnvironmentConnectionTargets, saveEnvironmentConnectionMapping, deleteEnvironmentConnectionMapping, type Connection, type ConnectionRequest, type EnvironmentConnectionTarget } from '@/api/engine/data-access'
import { beginRequest, cancelRequest, createRequestOwner, ownsRequest, settleRequest } from '@/utils/request-owner'
const user = useUserStore(), rows = ref<Connection[]>([]), keyword = ref(''), current = ref(1), total = ref(0), loading = ref(false), error = ref(''), testing = ref('')
const visible = ref(false), selected = ref<Connection>(), busy = ref(false), formError = ref(''), replaceCredentials = ref(false), baseline = ref('')
const mappingVisible = ref(false), mappingSource = ref<Connection>(), mappingError = ref(''), mappingBusy = ref(false), mappingSaving = ref(''), mappingOptions = ref<EnvironmentConnectionTarget[]>([])
const mappingTargets = ref<{ development: string; test: string; production: string }>({ development: '', test: '', production: '' })
const blank = (): ConnectionRequest => ({ name: '', type: 'HTTP', environment: 'default', config: {}, enabled: true })
const form = ref(blank()), baseUrl = ref(''), host = ref(''), port = ref(3306), database = ref(''), username = ref(''), password = ref(''), sslMode = ref('VERIFY_IDENTITY'), headers = ref<{ name: string; value: string }[]>([])
function can(row: Connection, permission: string) { return user.hasPermission(permission) && (user.session?.superAdmin || row.permissions.includes(permission)) }
const editable = computed(() => selected.value ? can(selected.value, 'connection:manage') : user.hasPermission('connection:manage'))
const serialize = () => JSON.stringify([form.value, baseUrl.value, host.value, port.value, database.value, username.value, password.value, sslMode.value, headers.value, replaceCredentials.value])
let sequence = 0
const editorOwner = createRequestOwner()
async function load() { const seq = ++sequence; loading.value = true; error.value = ''; try { const result = await fetchConnections({ keyword: keyword.value, current: current.value }); if (seq === sequence) { rows.value = result.list; total.value = result.total } } catch { if (seq === sequence) error.value = '连接加载失败，请刷新重试。' } finally { if (seq === sequence) loading.value = false } }
function search() { current.value = 1; void load() }
async function open(row?: Connection) {
  const { sequence: seq, controller } = beginRequest(editorOwner)
  try {
    const value = row ? await fetchConnection(row.id, controller.signal) : undefined
    if (!ownsRequest(editorOwner, seq, controller)) return
    selected.value = value
    form.value = value ? { name: value.name, type: value.type, environment: value.environment, config: {}, revision: value.revision, enabled: value.enabled } : blank()
    baseUrl.value = String(value?.config.baseUrl ?? ''); host.value = String(value?.config.host ?? ''); port.value = Number(value?.config.port ?? 3306)
    database.value = String(value?.config.database ?? ''); username.value = String(value?.config.username ?? ''); sslMode.value = String(value?.config.sslMode ?? 'VERIFY_IDENTITY')
    password.value = ''; headers.value = []; replaceCredentials.value = false; formError.value = ''; baseline.value = serialize(); visible.value = true
  } catch { if (ownsRequest(editorOwner, seq, controller)) error.value = '无法打开连接，请刷新后重试。' }
  finally { settleRequest(editorOwner, seq, controller) }
}
function changeType() { password.value = ''; headers.value = [] }
const requestLeave = useUnsavedChangesGuard(() => visible.value && (busy.value || serialize() !== baseline.value), () => {
  if (busy.value) { ElMessage.warning('操作尚未完成，请稍后再离开。'); return false }
  return ElMessageBox.confirm('连接修改尚未保存，确认放弃修改并离开？', '未保存修改', { confirmButtonText: '放弃修改', cancelButtonText: '继续编辑' }).then(() => true).catch(() => false)
})
async function beforeClose(done: () => void) { if (!await requestLeave()) return; cancelRequest(editorOwner); password.value = ''; headers.value = []; done() }
async function save() {
  if (!editable.value || busy.value) return
  if (!form.value.name.trim()) { formError.value = '请填写连接名称。'; return }
  const config: Record<string, unknown> = form.value.type === 'HTTP' ? { baseUrl: baseUrl.value } : { host: host.value, port: port.value, database: database.value, username: username.value, sslMode: sslMode.value }
  if (!selected.value || replaceCredentials.value) {
    if (form.value.type === 'MYSQL') config.password = password.value
    else { if (new Set(headers.value.map(h => h.name.toLowerCase())).size !== headers.value.length) { formError.value = '请求头名称不能重复。'; return }; config.headers = Object.fromEntries(headers.value.map(h => [h.name, h.value])) }
  }
  busy.value = true; formError.value = ''
  try { await saveConnection(selected.value?.id, { ...form.value, config }); password.value = ''; headers.value = []; visible.value = false; ElMessage.success('连接已保存'); await load() }
  catch (e: unknown) { formError.value = e instanceof Error ? e.message : '保存失败，当前配置已保留。' }
  finally { busy.value = false }
}
async function test(row: Connection) { testing.value = row.id; try { const success = await testConnection(row.id); if (success) ElMessage.success('连接测试成功'); else ElMessage.error('连接测试失败，请检查地址、凭证与访问策略。') } catch { ElMessage.error('无法测试此连接，请检查权限后重试。') } finally { testing.value = '' } }
async function openMappings(row: Connection) {
  mappingVisible.value = true; mappingSource.value = row; mappingError.value = ''; mappingTargets.value = { development: '', test: '', production: '' }; mappingBusy.value = true
  try {
    const [mappings, targets] = await Promise.all([fetchEnvironmentConnectionMappings(row.id), fetchEnvironmentConnectionTargets(row.id)])
    mappingOptions.value = targets.filter(target => target.type === row.type)
    for (const mapping of mappings) mappingTargets.value[mapping.environmentCode] = mapping.targetConnectionId
  } catch (failure: unknown) { mappingError.value = failure instanceof Error ? failure.message : '环境绑定加载失败，请重试。' }
  finally { mappingBusy.value = false }
}
async function saveMapping(environmentCode: 'development' | 'test' | 'production') {
  if (!mappingSource.value || mappingBusy.value) return
  const targetConnectionId = mappingTargets.value[environmentCode]
  if (!targetConnectionId) { mappingError.value = '请选择目标连接。'; return }
  mappingBusy.value = true; mappingSaving.value = environmentCode; mappingError.value = ''
  try { await saveEnvironmentConnectionMapping(mappingSource.value.id, { environmentCode, sourceConnectionId: mappingSource.value.id, targetConnectionId }); ElMessage.success('环境连接绑定已保存') }
  catch (failure: unknown) { mappingError.value = failure instanceof Error ? failure.message : '环境绑定保存失败，请重试。' }
  finally { mappingSaving.value = ''; mappingBusy.value = false }
}
async function deleteMapping(environmentCode: 'development' | 'test' | 'production') {
  if (!mappingSource.value || mappingBusy.value) return
  mappingBusy.value = true; mappingSaving.value = environmentCode; mappingError.value = ''
  try { await deleteEnvironmentConnectionMapping(mappingSource.value.id, environmentCode); mappingTargets.value[environmentCode] = ''; ElMessage.success('环境连接绑定已移除') }
  catch (failure: unknown) { mappingError.value = failure instanceof Error ? failure.message : '环境绑定移除失败，请重试。' }
  finally { mappingSaving.value = ''; mappingBusy.value = false }
}
onMounted(load)
onBeforeUnmount(() => { sequence++; cancelRequest(editorOwner) })
</script>
<style scoped src="./data-access.css"></style>
<style scoped>
.mapping-row { display: flex; width: 100%; gap: 10px; }
.mapping-row .el-select { min-width: 0; flex: 1; }
</style>
