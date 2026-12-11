<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <ElDrawer v-model="visible" :title="selected?.name || '组件详情'" size="min(680px, 100vw)" :close-on-click-modal="false" :before-close="done => { if (!busy) done() }" destroy-on-close>
    <ElSkeleton v-if="loading" :rows="5" animated />
    <ElAlert v-if="error" :title="error" type="error" :closable="false" role="alert" />
    <template v-if="selected && !loading">
      <p class="description">{{ selected.description || '按公开输入填写参数，调用固定版本的组件。' }}</p>
      <ElForm label-position="top" :disabled="busy" @submit.prevent="execute">
        <ElFormItem label="组件版本"><ElSelect v-model="version" placeholder="选择组件版本" @change="resetInputs"><ElOption v-for="item in versions" :key="item.version" :label="`v${item.version}`" :value="item.version" /></ElSelect></ElFormItem>
        <h2>输入</h2>
        <SchemaValueInput :schema="selected.inputSchema" :model-value="input" label="组件输入" root :errors="fields" @update:model-value="input = isObject($event) ? $event : {}" />
        <h2>输出字段</h2><SchemaSummary :schema="selected.outputSchema" />
        <p v-if="canUse" class="help">执行会调用该组件配置的数据操作或业务动作，请使用允许处理的数据。</p>
        <ElButton v-if="canUse" native-type="submit" type="primary" :loading="busy">执行组件</ElButton>
        <p v-else class="help">当前可查看契约，执行需要组件使用权限。</p>
      </ElForm>
      <section v-if="result" class="result" aria-live="polite">
        <div class="result-header">
          <h2>{{ result.success ? '执行结果' : '执行失败' }} <small>{{ result.durationMs }} ms</small></h2>
          <ElButton v-if="result.success" :icon="CopyDocument" :loading="copying" @click="copyResult">复制结果</ElButton>
        </div>
        <p>{{ result.message }}</p>
        <pre v-if="result.success" tabindex="0" aria-label="组件输出结果">{{ outputText }}</pre>
        <p class="help">执行标识：{{ result.executionId }}</p>
      </section>
    </template>
  </ElDrawer>
</template>
<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { CopyDocument } from '@element-plus/icons-vue'
import { fetchBusinessComponentVersions, executeBusinessComponent, type BusinessComponent, type ComponentExecution } from '@/api/engine/business-component'
import { validateFields, isObject, redactFields, type FieldViolation } from '@/types/engine/field-schema'
import { useUserStore } from '@/store/modules/user'
import SchemaValueInput from '@/components/schema/SchemaValueInput.vue'
import SchemaSummary from '@/components/schema/SchemaSummary.vue'
const user = useUserStore()
const visible = ref(false), busy = ref(false), loading = ref(false), error = ref('')
const versions = ref<BusinessComponent[]>([]), version = ref(0), input = ref<Record<string, unknown>>({}), fields = ref<FieldViolation[]>([]), result = ref<ComponentExecution>()
const selected = computed(() => versions.value.find(item => item.version === version.value))
const outputText = computed(() => result.value?.success && selected.value
  ? JSON.stringify(redactFields(selected.value.outputSchema, result.value.output), null, 2) : '')
const copying = ref(false)
const canUse = computed(() => user.hasPermission('component:use') && (user.session?.superAdmin || selected.value?.permissions.includes('component:use')))
let requestId = 0
async function open(row: BusinessComponent) {
  const seq = ++requestId; visible.value = true; error.value = ''; resetInputs(); versions.value = []; loading.value = true
  try { const list = await fetchBusinessComponentVersions(row.id); if (seq !== requestId) return; versions.value = list; version.value = row.version; if (!selected.value) error.value = '该版本已不可用，请刷新组件目录。' }
  catch { if (seq === requestId) error.value = '组件详情加载失败，请关闭后重试。' }
  finally { if (seq === requestId) loading.value = false }
}
function resetInputs() { input.value = {}; fields.value = []; result.value = undefined }
async function copyResult() {
  if (!outputText.value || copying.value) return
  if (!navigator.clipboard?.writeText) { ElMessage.warning('当前浏览器不支持自动复制，请选中结果手动复制。'); return }
  copying.value = true
  try { await navigator.clipboard.writeText(outputText.value); ElMessage.success('结果已复制') }
  catch { ElMessage.error('复制失败，请允许剪贴板访问或选中结果手动复制。') }
  finally { copying.value = false }
}
async function execute() {
  if (!selected.value || !canUse.value || busy.value) return
  fields.value = validateFields(selected.value.inputSchema, input.value).errors
  result.value = undefined; error.value = ''
  if (fields.value.length) { error.value = '请检查输入字段后再执行。'; return }
  busy.value = true
  try { result.value = await executeBusinessComponent(selected.value.id, selected.value.version, input.value); fields.value = result.value.fields }
  catch (failure: unknown) { error.value = failure instanceof Error ? failure.message : '执行失败，请重试。' }
  finally { busy.value = false }
}
defineExpose({ open })
</script>
<style scoped>
h2 { font-size: 16px; margin: 26px 0 14px; }
small { font-size: 13px; font-weight: 400; margin-left: 8px; }
.description, .help { color: var(--yc-color-text-secondary); line-height: 1.7; overflow-wrap: anywhere; }
.help { font-size: 13px; }
.result { border-top: 1px solid var(--yc-color-border); margin-top: 24px; }
.result-header { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 12px; margin: 26px 0 14px; }
.result-header h2 { margin: 0; }
pre { padding: 14px; background: var(--yc-color-surface); overflow: auto; max-height: 360px; white-space: pre-wrap; overflow-wrap: anywhere; }
.el-alert { margin-bottom: 16px; }
</style>
