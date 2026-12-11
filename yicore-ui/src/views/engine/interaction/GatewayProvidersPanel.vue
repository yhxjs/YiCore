<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <section class="gateway-panel">
    <header><div><h2>网关注册方</h2><p>先配置网关与接入凭证，业务应用再主动注册。展开网关即可查看实例和动作。</p></div><div class="toolbar"><ElButton :loading="loading" @click="load()">刷新</ElButton><ElButton v-if="canManage" type="primary" @click="open()">新建注册方</ElButton></div></header>
    <ElAlert v-if="error" :title="error" type="error" :closable="false" role="alert" />
    <ArtTable row-key="id" :loading="loading" :data="rows" :pagination="pagination" @pagination:current-change="changePage" @pagination:size-change="changeSize" empty-text="暂无网关注册方。配置接入凭证后，业务应用才能注册。" @expand-change="onExpand" :columns="[
        { type: 'expand', useSlot: true, slotName: 'cell0' },
        { prop: 'name', label: '网关名称', minWidth: 150, mobileRole: 'title' },
        { prop: 'code', label: '网关标识', minWidth: 150 },
        { label: '接入状态', width: 110, useSlot: true, slotName: 'cell3', mobileRole: 'badge' },
        { label: '在线 / 总实例', width: 130, useSlot: true, slotName: 'cell4' },
        { label: '动作数', width: 85, useSlot: true, slotName: 'cell5' },
        { label: '操作', width: 125, useSlot: true, slotName: 'cell6', mobileRole: 'operation' }
      ]">
      <template #cell0="{ row }"><div class="gateway-details">
        <div class="section-title"><h3>注册实例</h3><span>每 10 秒刷新 · 心跳超过 90 秒视为离线</span></div>
        <ElAlert v-if="row.instancesTruncated" title="仅展示最近 200 个实例，在线实例优先。下方数量仅统计已展示实例；调用路由仍使用全部在线实例。" type="info" :closable="false" />
        <ArtTable row-key="instanceId" :data="row.instances" empty-text="尚未收到实例注册，业务应用配置凭证后会自动上报实例地址。" :columns="[
        { prop: 'instanceId', label: '实例标识', minWidth: 145, mobileRole: 'title' },
        { prop: 'ip', label: '来源 IP', minWidth: 140 },
        { prop: 'endpoint', label: '调用地址', minWidth: 240, showOverflowTooltip: true },
        { label: '状态', width: 90, useSlot: true, slotName: 'cell3', mobileRole: 'badge' },
        { label: '最近心跳', minWidth: 180, useSlot: true, slotName: 'cell4' }
      ]">
      <template #cell3="scope"><ElTag :type="scope.row.online ? 'success' : 'info'">{{ scope.row.online ? '在线' : '离线' }}</ElTag></template>
      <template #cell4="scope">{{ formatTime(scope.row.heartbeatAt) }}</template>
    </ArtTable>
        <h3>已注册动作</h3><ArtTable :data="row.actions" empty-text="应用注册后会同步可用动作。" :columns="[
        { prop: 'name', label: '动作名称', minWidth: 140, mobileRole: 'title' },
        { prop: 'code', label: '动作标识', minWidth: 140 },
        { prop: 'desc', label: '说明', minWidth: 200, mobileRole: 'summary' },
        { label: '输入参数', minWidth: 200, useSlot: true, slotName: 'cell3' }
      ]">
      <template #cell3="scope">{{ (scope.row.params ?? []).map((p: YcActionParamVO) => `${p.label || p.name}${p.required ? '（必填）' : ''}`).join('、') || '无' }}</template>
    </ArtTable>
      </div></template>
      <template #cell3="{ row }"><ElTag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '已启用' : '已停用' }}</ElTag></template>
      <template #cell4="{ row }">{{ row.instances.filter((i: GatewayInstance) => i.online).length }} / {{ row.instances.length }}{{ row.instancesTruncated ? '（部分）' : '' }}</template>
      <template #cell5="{ row }">{{ row.actions.length }}</template>
      <template #cell6="{ row }"><ElButton link type="primary" @click="open(row as GatewayProvider)">{{ canManage ? '配置与鉴权' : '查看配置' }}</ElButton></template>
    </ArtTable>
    <ElDialog v-model="visible" :title="selected ? '网关注册方配置' : '新建网关注册方'" width="620px" :close-on-click-modal="false" :before-close="closeConfig">
      <ElAlert v-if="formError" :title="formError" type="error" :closable="false" role="alert" />
      <ElForm label-position="top" :disabled="busy || !canManage" @submit.prevent="save">
        <ElFormItem label="网关名称" required><ElInput v-model="form.name" aria-label="网关名称" maxlength="128" placeholder="例如：订单业务网关" /></ElFormItem>
        <ElFormItem label="网关标识" required><ElInput v-model="form.code" aria-label="网关标识" :disabled="!!selected" maxlength="64" placeholder="例如：order_gateway" /></ElFormItem>
        <ElFormItem label="说明"><ElInput v-model="form.description" aria-label="网关说明" maxlength="512" /></ElFormItem>
        <ElFormItem label="允许接入"><ElSwitch v-model="enabled" aria-label="允许接入" /></ElFormItem>
        <p class="help">实例启动后使用凭证主动注册并上报调用地址，无需在此逐台填写。</p>
      </ElForm>
      <div class="auth-info"><h3>接入鉴权</h3><p>奕枢 HTTP RPC · HMAC-SHA256 请求与响应签名</p><p>注册入口：<code>/api/gateway/rpc</code></p><template v-if="selected"><p>Access Key：<code>{{ selected.accessKey }}</code></p><ElButton v-if="canManage" :disabled="busy" @click="rotate">重置接入密钥</ElButton><p class="help">密钥仅在生成时显示。重置后，业务应用需更新密钥并重新注册。</p></template><p v-else class="help">保存后生成 Access Key 和 Secret，请将凭证配置到对应业务应用。</p></div>
      <template #footer><ElButton :disabled="busy" @click="closeConfig(() => visible = false)">关闭</ElButton><ElButton v-if="canManage" type="primary" :loading="busy" @click="save">保存配置</ElButton></template>
    </ElDialog>
    <ElDialog :model-value="!!credential" title="保存接入凭证" width="600px" :show-close="false" :close-on-click-modal="false" :close-on-press-escape="false">
      <p>Secret 仅显示这一次，请复制到业务应用的安全配置中。</p>
      <ElForm label-position="top"><ElFormItem label="Access Key"><ElInput :model-value="credential?.accessKey" readonly aria-label="Access Key" /></ElFormItem><ElFormItem label="Secret"><ElInput :model-value="credential?.secret" readonly aria-label="Secret" /></ElFormItem></ElForm>
      <template #footer><ElButton type="primary" @click="credential = undefined">已保存凭证</ElButton></template>
    </ElDialog>
  </section>
</template>
<script setup lang="ts">
import ArtTable from '@/components/ArtTable.vue'
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useUserStore } from '@/store/modules/user'
import { createGatewayProvider, fetchGatewayProviders, rotateGatewayCredential, updateGatewayProvider, type GatewayCredential, type GatewayForm, type GatewayInstance, type GatewayProvider } from '@/api/engine/gateway'
import type { YcActionParamVO } from '@/api/engine/action'
import { useUnsavedChangesGuard } from '@/hooks/core/useUnsavedChangesGuard'
const user = useUserStore(), canManage = computed(() => user.hasPermission('interaction:manage'))
const rows = ref<GatewayProvider[]>([]), loading = ref(false), error = ref(''), visible = ref(false), busy = ref(false), formError = ref('')
const pagination = reactive({ current: 1, size: 10, total: 0 })
const selected = ref<GatewayProvider>(), credential = ref<GatewayCredential>()
const form = reactive<GatewayForm>({ code: '', name: '', description: '', enabled: true })
const enabled = computed({ get: () => form.enabled, set: (value: boolean) => { form.enabled = value } })
const requestLeave = useUnsavedChangesGuard(() => busy.value || !!credential.value, () => {
  ElMessage.warning(busy.value ? '配置操作尚未完成，请稍候。' : '请先保存接入凭证并点击“已保存凭证”。')
  return false
})
defineExpose({ requestLeave })
async function closeConfig(done: () => void) { if (await requestLeave()) done() }
let alive = true, sessionOwner = 0
let identity = user.session ? `${user.session.tenantId}/${user.session.userId}` : undefined
watch([() => user.session, () => Object.keys(user.info).length === 0], ([session, expired]) => {
  // Session refresh can temporarily set session=null on network failure; only a known
  // identity change or explicit expiry invalidates an in-flight one-time credential.
  const next = session ? `${session.tenantId}/${session.userId}` : undefined
  if (expired || next !== undefined && identity !== undefined && next !== identity) {
    ++sessionOwner; credential.value = undefined
  }
  if (next !== undefined) identity = next
}, { flush: 'sync' })
let pending: AbortController | undefined, expanded = false, timer: ReturnType<typeof setInterval> | undefined
async function load(quiet = false) {
  if (quiet && (pending || document.hidden)) return
  pending?.abort(); const controller = new AbortController(); pending = controller
  if (!quiet) loading.value = true
  try { const result = await fetchGatewayProviders({ current: pagination.current, size: pagination.size }, controller.signal); if (!controller.signal.aborted) { rows.value = result.list; pagination.total = result.total; error.value = '' } }
  catch { if (!controller.signal.aborted) error.value = '注册方与实例加载失败，请刷新重试。' }
  finally { if (pending === controller) { loading.value = false; pending = undefined } }
}
function changePage(current: number) { pagination.current = current; rows.value = []; expanded = false; void load() }
function changeSize(size: number) { pagination.size = size; changePage(1) }
function onExpand(_row: object, list: object[] | boolean) { expanded = typeof list === 'boolean' ? list : list.length > 0 }
function open(row?: GatewayProvider) {
  if (busy.value || credential.value) return
  selected.value = row; Object.assign(form, row ? { code: row.code, name: row.name, description: row.description, enabled: row.enabled } : { code: '', name: '', description: '', enabled: true })
  formError.value = ''; visible.value = true
}
async function save() {
  if (busy.value || credential.value || !canManage.value) return
  const data = { ...form, code: form.code.trim(), name: form.name.trim() }
  if (!/^[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}$/.test(data.code) || !data.name) { formError.value = '请填写有效的网关名称和标识。'; return }
  busy.value = true; formError.value = ''
  const owner = sessionOwner
  try {
    const result = selected.value ? await updateGatewayProvider(selected.value.id, { ...data, revision: selected.value.revision }) : await createGatewayProvider(data)
    if (!alive || owner !== sessionOwner) return
    if (result) credential.value = result
    visible.value = false; ElMessage.success('注册方配置已保存'); await load()
  }
  catch (e) { if (alive && owner === sessionOwner) formError.value = e instanceof Error ? e.message : '保存失败，请重试' }
  finally { busy.value = false }
}
async function rotate() {
  if (!selected.value || busy.value || credential.value || !canManage.value) return
  const id = selected.value.id, owner = sessionOwner
  busy.value = true
  try {
    try { await ElMessageBox.confirm('重置后旧密钥立即失效，所有实例需要更新密钥并重新注册。', '重置接入密钥', { type: 'warning', confirmButtonText: '重置', cancelButtonText: '取消' }) } catch { return }
    if (!alive || owner !== sessionOwner || !canManage.value) return
    const result = await rotateGatewayCredential(id)
    if (!alive || owner !== sessionOwner) return
    credential.value = result; await load()
  }
  catch (e) { if (alive && owner === sessionOwner) formError.value = e instanceof Error ? e.message : '重置失败，请重试' }
  finally { busy.value = false }
}
const formatTime = (value: string) => new Date(value).toLocaleString('zh-CN', { hour12: false })
onMounted(() => { void load(); timer = setInterval(() => { if (expanded) void load(true) }, 10_000) })
onBeforeUnmount(() => { alive = false; pending?.abort(); clearInterval(timer); credential.value = undefined })
</script>
<style scoped>
.gateway-panel { padding: 12px 4px; } header, .section-title { display: flex; justify-content: space-between; align-items: center; gap: 16px; } header { margin-bottom: 22px; } h2 { margin: 0; font-size: 18px; } h3 { margin: 16px 0 12px; font-size: 14px; } p, .section-title span { color: var(--yc-color-text-secondary); font-size: 13px; line-height: 1.7; } .toolbar { display: flex; flex-shrink: 0; } .gateway-details { padding: 8px 24px 24px; background: var(--el-fill-color-lighter); } .help { margin-top: -8px; } .auth-info { padding: 4px 16px 12px; border-radius: 8px; background: var(--el-fill-color-light); } .auth-info code { overflow-wrap: anywhere; } .auth-info .help { margin-top: 8px; } .el-alert { margin-bottom: 16px; } :deep(.el-dialog) { max-width: calc(100vw - 24px); } @media (max-width: 767px) { header { align-items: flex-start; flex-direction: column; } .gateway-details { padding: 8px; } .section-title { align-items: flex-start; flex-direction: column; gap: 0; } }
</style>
