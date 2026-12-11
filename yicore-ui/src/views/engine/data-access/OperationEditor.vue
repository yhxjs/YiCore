<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <ElDrawer v-model="visible" :title="stored ? '数据操作配置' : '新建数据操作'" size="min(820px, 100vw)" :before-close="beforeClose" :close-on-click-modal="false">
    <div v-loading="loading"><ElAlert v-if="error" :title="error" type="error" :closable="false" role="alert" />
      <p v-if="stored" class="help">{{ dirty ? '有未保存修改' : '草稿已保存' }} · {{ stored.publishedVersion ? `已发布 v${stored.publishedVersion}` : '尚未发布' }}</p>
      <ElTabs v-model="tab"><ElTabPane label="操作定义" name="definition" /><ElTabPane label="输入输出" name="schema" /><ElTabPane label="样例与预览" name="preview" /></ElTabs>
      <ElForm :disabled="busy || loading" label-position="top" @submit.prevent="save">
        <template v-if="tab === 'definition'">
          <div class="two-columns"><ElFormItem label="名称" required><ElInput v-model="form.name" aria-label="数据操作名称" maxlength="128" /></ElFormItem><ElFormItem label="编码" required><ElInput v-model="form.code" aria-label="数据操作编码" :disabled="!!stored" placeholder="例如 customerProfile" /></ElFormItem></div>
          <ElFormItem label="公开说明"><ElInput v-model="form.description" aria-label="数据操作说明" type="textarea" maxlength="1000" placeholder="说明输入要求与返回内容" /></ElFormItem>
          <ElFormItem label="数据类型"><ElSelect v-model="form.type" aria-label="数据操作类型" placeholder="选择数据类型" :disabled="!!stored" @change="changeType"><ElOption label="HTTP API" value="HTTP" /><ElOption label="MySQL 查询" value="MYSQL" /><ElOption label="静态 JSON" value="STATIC" /></ElSelect></ElFormItem>
          <ElFormItem v-if="form.type !== 'STATIC'" label="数据连接" required><ElSelect v-model="form.connectionId" aria-label="操作数据连接" filterable remote :remote-method="searchConnections" :loading="connectionsLoading" placeholder="搜索已授权连接"><ElOption v-for="c in availableConnections" :key="c.id" :label="`${c.name} · ${c.environment}`" :value="c.id" /></ElSelect></ElFormItem>
          <template v-if="form.type === 'HTTP'"><div class="two-columns"><ElFormItem label="请求方法"><ElSelect v-model="method" aria-label="HTTP 请求方法" placeholder="选择请求方法"><ElOption label="GET" value="GET" /><ElOption label="POST（查询或业务动作）" value="POST" /></ElSelect></ElFormItem><ElFormItem label="超时（毫秒）"><ElInputNumber v-model="timeoutMs" aria-label="请求超时" :min="1" :max="10000" /></ElFormItem></div><ElFormItem label="相对路径"><ElInput v-model="path" aria-label="请求路径" placeholder="/customers/${customerId}" /></ElFormItem><p class="help">路径参数引用输入字段。POST 会发送完整输入对象作为 JSON；业务动作按下方的幂等约定配置。</p><h2>查询参数</h2><div v-for="(entry, index) in query" :key="index" class="header-row"><ElInput v-model="entry.name" :aria-label="`查询参数名 ${index + 1}`" placeholder="参数名" /><ElSelect v-model="entry.field" :aria-label="`查询参数来源 ${index + 1}`" placeholder="输入字段"><ElOption v-for="(_, key) in form.inputSchema.properties" :key="key" :label="String(key)" :value="String(key)" /></ElSelect><ElButton @click="query.splice(index, 1)">删除</ElButton></div><ElButton :disabled="query.length >= 30" @click="query.push({ name: '', field: '' })">添加查询参数</ElButton><ElFormItem label="响应字段路径（可选）"><ElInput v-model="responsePath" aria-label="响应字段路径" placeholder="例如 result.customer，留空使用整个响应" /></ElFormItem><ElCheckbox v-model="paginationEnabled">启用游标分页</ElCheckbox><template v-if="paginationEnabled"><div class="two-columns"><ElFormItem label="游标请求参数"><ElInput v-model="cursorParameter" aria-label="游标请求参数" placeholder="cursor" /></ElFormItem><ElFormItem label="下一页游标路径"><ElInput v-model="nextCursorPath" aria-label="下一页游标路径" placeholder="nextCursor" /></ElFormItem><ElFormItem label="最大页数"><ElInputNumber v-model="maxPages" aria-label="最大页数" :min="1" :max="10" /></ElFormItem><ElFormItem label="最大总记录数"><ElInputNumber v-model="maxRecords" aria-label="最大总记录数" :min="1" :max="1000" /></ElFormItem></div><p class="help">分页仅支持 GET。响应字段必须为列表；游标为空时结束，超过页数或记录上限会报错。</p></template></template>
          <template v-else-if="form.type === 'MYSQL'"><ElFormItem label="只读 SQL" required><ElInput v-model="sql" aria-label="查询 SQL" type="textarea" :rows="7" placeholder="SELECT name FROM customer WHERE id = ${customerId}" /></ElFormItem><p class="help">参数必须先声明为输入字段，执行时使用参数绑定。</p><ElCheckbox v-model="single">返回单条记录</ElCheckbox><ElFormItem label="最大记录数"><ElInputNumber v-model="maxRows" aria-label="最大查询记录数" :min="1" :max="1000" /></ElFormItem></template>
          <ElFormItem v-else label="静态数据（JSON）" required><ElInput v-model="staticText" aria-label="静态 JSON 数据" type="textarea" :rows="10" placeholder='{"name": "示例"}' /></ElFormItem>
          <HttpRetrySettings v-if="form.type === 'HTTP'" v-model="form.definition" :input-schema="form.inputSchema" />
        </template>
        <template v-else-if="tab === 'schema'"><h2>输入字段</h2><SchemaDefinitionEditor v-model="form.inputSchema" label="操作输入" root @validity="inputValid = $event" /><h2>输出字段</h2><p class="help">查询结果放在 data 字段中。只返回在这里声明的字段。</p><SchemaDefinitionEditor v-model="form.outputSchema" label="操作输出" root @validity="outputValid = $event" /></template>
        <template v-else>
          <ElAlert v-if="dirty || !stored" title="请先保存配置，再预览当前草稿。" type="info" :closable="false" />
          <h2>输入样例</h2><SchemaValueInput :schema="form.inputSchema" :model-value="previewInput" root label="操作输入样例" @update:model-value="setPreviewInput" />
          <ElFormItem label="预览方式"><ElRadioGroup v-model="live"><ElRadio :value="false">使用样例</ElRadio><ElRadio :value="true" :disabled="!canLive">真实调用</ElRadio></ElRadioGroup></ElFormItem>
          <ElFormItem v-if="!live && form.type !== 'STATIC'" label="外部响应样例（JSON）"><ElInput v-model="sampleText" aria-label="外部响应样例" type="textarea" :rows="5" placeholder='{"name": "示例"}' /></ElFormItem>
          <p class="help">预览最多返回 64 KiB、1000 条记录。真实调用需要操作测试权限及连接测试权限；业务动作会在外部系统产生实际结果。</p>
          <ElButton :disabled="!stored || dirty || busy || live && !canLive" :loading="busy && action === 'preview'" @click="preview">预览数据</ElButton>
          <template v-if="previewResult"><ElAlert :title="previewResult.message" :type="previewResult.success ? 'info' : 'error'" :closable="false" /><p class="help">耗时 {{ previewResult.durationMs }} 毫秒<span v-if="previewResult.connectionRevision"> · 连接修订 {{ previewResult.connectionRevision }}</span></p><pre v-if="previewResult.success" class="preview-output">{{ JSON.stringify(previewResult.output, null, 2) }}</pre><ElButton v-if="previewResult.success" :disabled="busy" @click="adoptSchema">采用样例推断字段</ElButton><p v-if="previewResult.success" class="help">样例推断不自动标记必填字段。采用后请检查类型、空值、必填与敏感字段设置。</p></template>
        </template>
      </ElForm>
    </div>
    <template #footer><div class="toolbar"><ElButton :disabled="busy" @click="beforeClose(() => visible = false)">关闭</ElButton><ElButton :disabled="busy || loading || !inputValid || !outputValid" :loading="busy && action === 'save'" @click="save">保存配置</ElButton><ElButton v-if="canPublish" type="primary" :disabled="busy || loading || !stored || dirty" :loading="busy && action === 'publish'" @click="publish">发布新版本</ElButton></div></template>
  </ElDrawer>
</template>
<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useUserStore } from '@/store/modules/user'
import { useUnsavedChangesGuard } from '@/hooks/core/useUnsavedChangesGuard'
import * as api from '@/api/engine/data-access'
import { emptyObjectSchema, validateFields, type FieldSchema } from '@/types/engine/field-schema'
import SchemaDefinitionEditor from '@/components/schema/SchemaDefinitionEditor.vue'
import SchemaValueInput from '@/components/schema/SchemaValueInput.vue'
import HttpRetrySettings from './HttpRetrySettings.vue'
import { beginRequest, cancelRequest, createRequestOwner, ownsRequest, settleRequest } from '@/utils/request-owner'
const emit = defineEmits<{ saved: [] }>(), user = useUserStore()
const blank = (): api.OperationRequest => ({ code: '', name: '', description: '', type: 'STATIC', definition: { data: {} }, inputSchema: emptyObjectSchema(), outputSchema: { type: 'object', properties: { data: emptyObjectSchema() }, required: ['data'] } })
const visible = ref(false), loading = ref(false), busy = ref(false), error = ref(''), action = ref(''), tab = ref('definition'), stored = ref<api.OperationDraft>(), form = ref(blank()), baseline = ref('')
const staticText = ref('{}'), sql = ref(''), single = ref(false), maxRows = ref(1000), method = ref('GET'), path = ref('/'), timeoutMs = ref(5000), responsePath = ref(''), query = ref<{ name: string; field: string }[]>([])
const paginationEnabled = ref(false), cursorParameter = ref('cursor'), nextCursorPath = ref('nextCursor'), maxPages = ref(5), maxRecords = ref(1000)
const connections = ref<api.Connection[]>([]), connectionsLoading = ref(false), inputValid = ref(true), outputValid = ref(true), previewInput = ref<Record<string, unknown>>({}), sampleText = ref('{}'), live = ref(false), previewResult = ref<api.DataPreview>()
const serialize = () => JSON.stringify([form.value, staticText.value, sql.value, single.value, maxRows.value, method.value, path.value, timeoutMs.value, responsePath.value, query.value, paginationEnabled.value, cursorParameter.value, nextCursorPath.value, maxPages.value, maxRecords.value])
const dirty = computed(() => serialize() !== baseline.value)
const canPublish = computed(() => user.hasPermission('datasource:publish') && (!stored.value || user.session?.superAdmin || stored.value.permissions.includes('datasource:publish')))
const selectedConnection = computed(() => connections.value.find(c => c.id === form.value.connectionId))
const canLive = computed(() => !!stored.value && user.hasPermission('datasource:test') && (user.session?.superAdmin || stored.value.permissions.includes('datasource:test')) && (form.value.type === 'STATIC' || user.hasPermission('connection:test') && !!selectedConnection.value && (user.session?.superAdmin || selectedConnection.value.permissions.includes('connection:test'))))
const availableConnections = computed(() => connections.value.filter(c => c.type === form.value.type && c.enabled && (user.session?.superAdmin || c.permissions.includes('connection:use'))))
function apply(row?: api.OperationDraft) {
  stored.value = row; form.value = row ? JSON.parse(JSON.stringify(row.draft)) as api.OperationRequest : blank()
  const d = form.value.definition; staticText.value = JSON.stringify(d.data ?? {}, null, 2); sql.value = String(d.sql ?? ''); single.value = d.single === true; maxRows.value = Number(d.maxRows ?? 1000)
  method.value = String(d.method ?? 'GET'); path.value = String(d.path ?? '/'); timeoutMs.value = Number(d.timeoutMs ?? 5000); responsePath.value = String(d.responsePath ?? '')
  query.value = d.query && typeof d.query === 'object' ? Object.entries(d.query).map(([name, field]) => ({ name, field: String(field) })) : []
  const pagination = d.pagination && typeof d.pagination === 'object' ? d.pagination as Record<string, unknown> : undefined
  paginationEnabled.value = !!pagination; cursorParameter.value = String(pagination?.cursorParameter ?? 'cursor'); nextCursorPath.value = String(pagination?.nextCursorPath ?? 'nextCursor'); maxPages.value = Number(pagination?.maxPages ?? 5); maxRecords.value = Number(pagination?.maxRecords ?? 1000)
  baseline.value = serialize(); previewResult.value = undefined
}
const draftOwner = createRequestOwner(), connectionsOwner = createRequestOwner()
function cancelLoading() {
  cancelRequest(draftOwner); cancelRequest(connectionsOwner)
  loading.value = false; connectionsLoading.value = false
}
async function open(id?: string) {
  cancelLoading()
  const { sequence, controller } = beginRequest(draftOwner)
  const current = () => ownsRequest(draftOwner, sequence, controller)
  visible.value = true; loading.value = true; error.value = ''; tab.value = 'definition'; inputValid.value = true; outputValid.value = true; previewInput.value = {}; live.value = false; sampleText.value = '{}'; connections.value = []; apply()
  try {
    if (id) {
      const row = await api.fetchOperationDraft(id, controller.signal)
      if (!current()) return
      apply(row)
    }
    await searchConnections('')
    if (!current()) return
    if (form.value.connectionId && !connections.value.some(c => c.id === form.value.connectionId)) {
      const connection = await api.fetchConnection(form.value.connectionId, controller.signal)
      if (current()) connections.value.push(connection)
    }
  } catch { if (current()) error.value = '操作或连接加载失败，请关闭后重试。' }
  finally { if (settleRequest(draftOwner, sequence, controller)) loading.value = false }
}
async function searchConnections(keyword: string) {
  if (!user.hasPermission('connection:read')) return
  const { sequence, controller } = beginRequest(connectionsOwner)
  connectionsLoading.value = true
  try {
    const page = await api.fetchConnections({ keyword }, controller.signal)
    if (ownsRequest(connectionsOwner, sequence, controller)) {
      const selected = selectedConnection.value; connections.value = page.list
      if (selected && !page.list.some(c => c.id === selected.id)) connections.value.push(selected)
    }
  } catch { if (ownsRequest(connectionsOwner, sequence, controller)) error.value = '数据连接加载失败，请重试。' }
  finally { if (settleRequest(connectionsOwner, sequence, controller)) connectionsLoading.value = false }
}
function changeType() { form.value.connectionId = undefined; previewResult.value = undefined; live.value = false }
function definition(): Record<string, unknown> {
  if (form.value.type === 'STATIC') return { data: JSON.parse(staticText.value) as unknown }
  if (form.value.type === 'MYSQL') {
    const { maxResultBytes, maxColumnBytes } = form.value.definition
    return { sql: sql.value, single: single.value, maxRows: maxRows.value,
      ...(maxResultBytes !== undefined ? { maxResultBytes } : {}), ...(maxColumnBytes !== undefined ? { maxColumnBytes } : {}) }
  }
  if (new Set(query.value.map(q => q.name)).size !== query.value.length) throw new Error('查询参数名不能重复。')
  const retry = form.value.definition
  return { method: method.value, path: path.value, timeoutMs: timeoutMs.value, responsePath: responsePath.value, query: Object.fromEntries(query.value.map(q => [q.name, q.field])), ...(retry.maxRetries !== undefined ? { maxRetries: retry.maxRetries, retryIntervalMs: retry.retryIntervalMs ?? 100 } : {}), ...(retry.idempotency ? { idempotency: retry.idempotency } : {}), ...(paginationEnabled.value ? { pagination: { cursorParameter: cursorParameter.value, nextCursorPath: nextCursorPath.value, maxPages: maxPages.value, maxRecords: maxRecords.value } } : {}) }
}
async function run(task: string, fn: () => Promise<void>) { if (busy.value) return; busy.value = true; action.value = task; error.value = ''; try { await fn() } catch (e: unknown) { error.value = e instanceof Error ? e.message : '操作失败，当前编辑内容已保留。' } finally { busy.value = false; action.value = '' } }
async function save() { await run('save', async () => { if (!form.value.name.trim() || !form.value.code.trim()) throw new Error('请填写数据操作名称和编码。'); const id = await api.saveOperation(stored.value?.id, { ...form.value, definition: definition(), revision: stored.value?.revision }); apply(await api.fetchOperationDraft(id)); ElMessage.success('数据操作已保存'); emit('saved') }) }
async function publish() { if (!stored.value || dirty.value || !canPublish.value) return; await run('publish', async () => { await api.publishOperation(stored.value!.id, stored.value!.revision); apply(await api.fetchOperationDraft(stored.value!.id)); ElMessage.success('新版本已发布，已有流程继续使用原版本'); emit('saved') }) }
function setPreviewInput(value: unknown) { if (value && typeof value === 'object' && !Array.isArray(value)) previewInput.value = value as Record<string, unknown> }
async function preview() { if (!stored.value || dirty.value) return; await run('preview', async () => { const input = validateFields(form.value.inputSchema, previewInput.value); if (input.errors.length) throw new Error('请补全预览输入并检查字段类型。'); previewResult.value = await api.previewOperation(stored.value!.id, input.value as Record<string, unknown>, live.value, !live.value && form.value.type !== 'STATIC' ? JSON.parse(sampleText.value) as unknown : null) }) }
function adoptSchema() { if (!previewResult.value?.success) return; const schema = JSON.parse(JSON.stringify(previewResult.value.inferredSchema)) as FieldSchema; preserveSensitive(form.value.outputSchema, schema); form.value.outputSchema = schema; tab.value = 'schema' }
function preserveSensitive(previous: FieldSchema, next: FieldSchema) { if (previous['x-sensitive']) next['x-sensitive'] = true; Object.entries(next.properties ?? {}).forEach(([name, field]) => { const old = previous.properties?.[name]; if (old) preserveSensitive(old, field) }); if (previous.items && next.items) preserveSensitive(previous.items, next.items) }
const requestLeave = useUnsavedChangesGuard(() => visible.value && (busy.value || dirty.value), () => {
  if (busy.value) { ElMessage.warning('操作尚未完成，请稍后再离开。'); return false }
  return ElMessageBox.confirm('配置修改尚未保存，确认放弃修改并离开？', '未保存修改', { confirmButtonText: '放弃修改', cancelButtonText: '继续编辑' }).then(() => true).catch(() => false)
})
async function beforeClose(done: () => void) { if (!await requestLeave()) return; cancelLoading(); done() }
onBeforeUnmount(cancelLoading)
defineExpose({ open })
</script>
<style scoped src="./data-access.css"></style>
