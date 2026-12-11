<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div class="extraction-panel">
    <p class="help">已选择 {{ nodeIds.length }} 个节点。检查后确认公开输入输出，发布为固定版本组件并替换原片段。其他流程可从组件目录复用。</p>
    <ElAlert v-if="error" :title="error" type="error" :closable="false" role="alert" />
    <ElForm label-position="top" :disabled="busy">
      <ElFormItem label="组件名称"><ElInput v-model="form.name" aria-label="封装组件名称" placeholder="如 客户资料清洗" maxlength="124" /></ElFormItem>
      <ElFormItem label="组件编码"><ElInput v-model="form.code" aria-label="封装组件编码" placeholder="如 normalize_customer" maxlength="128" /></ElFormItem>
      <ElFormItem label="分类"><ElInput v-model="form.category" aria-label="封装组件分类" placeholder="如 客户数据" maxlength="64" /></ElFormItem>
      <ElFormItem label="使用说明"><ElInput v-model="form.description" aria-label="封装组件说明" type="textarea" placeholder="说明输入要求、处理结果和失败情况" maxlength="1000" /></ElFormItem>
      <template v-if="view">
        <section v-for="direction in directions" :key="direction.key"><h2>{{ direction.label }}</h2><p v-if="!view[direction.key].length" class="help">没有跨边界的{{ direction.label }}。</p>
          <ElFormItem v-for="field in view[direction.key]" :key="field.key" :label="`${field.label} · ${typeLabels[fieldType(field.schema)]}${field.required ? ' · 必填' : ' · 可选'}`">
            <ElInput v-model="form[direction.names][field.key]" :aria-label="`${direction.label}${field.key}字段名`" placeholder="填写对外字段名" maxlength="64" />
          </ElFormItem>
        </section>
      </template>
      <div class="actions"><ElButton :loading="busy && action === 'check'" :disabled="busy || !validMetadata" @click="check">检查选区与接口</ElButton><ElButton type="primary" :loading="busy && action === 'extract'" :disabled="busy || !reviewed" @click="extract">发布组件并替换</ElButton></div>
      <p v-if="view && !reviewed" class="help">接口或组件信息已修改，请重新检查。</p>
    </ElForm>
    <p class="help">选区必须包含完整分支、循环或错误结构。替换失败会保留原流程；成功后可在画布撤销替换，已发布组件会保留。</p>
  </div>
</template>
<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { checkExtraction, extractFlowComponent, type ExtractionRequest, type ExtractionView, type ExtractionResult } from '@/api/engine/business-flow'
import type { FlowDraft } from '@/types/engine/business-flow'
import { fieldType, typeLabels } from '@/types/engine/field-schema'
const props = defineProps<{ draft: FlowDraft; nodeIds: string[] }>()
const emit = defineEmits<{ extracted: [value: ExtractionResult] }>()
const form = reactive({ name: '', code: '', description: '', category: '', inputNames: {} as Record<string, string>, outputNames: {} as Record<string, string> })
const view = ref<ExtractionView>(), error = ref(''), busy = ref(false), action = ref(''), receipt = ref('')
const directions = [{ key: 'inputs', names: 'inputNames', label: '公开输入' }, { key: 'outputs', names: 'outputNames', label: '公开输出' }] as const
const validMetadata = computed(() => !!form.name.trim() && /^[A-Za-z][A-Za-z0-9_-]{0,127}$/.test(form.code))
const payload = (): ExtractionRequest => ({ ...form, name: form.name.trim(), revision: props.draft.revision, documentHash: props.draft.documentHash, nodeIds: props.nodeIds })
const reviewed = computed(() => !!view.value && receipt.value === JSON.stringify(payload()))
async function check() {
  if (busy.value || !validMetadata.value) return
  busy.value = true; action.value = 'check'; error.value = ''; receipt.value = ''
  try {
    view.value = await checkExtraction(props.draft.id, payload())
    form.inputNames = Object.fromEntries(view.value.inputs.map(f => [f.key, f.name])); form.outputNames = Object.fromEntries(view.value.outputs.map(f => [f.key, f.name]))
    receipt.value = JSON.stringify(payload())
  } catch (failure: unknown) { view.value = undefined; error.value = failure instanceof Error ? failure.message : '选区检查失败，请检查结构和字段引用。' }
  finally { busy.value = false; action.value = '' }
}
async function extract() {
  if (busy.value || !reviewed.value) return
  busy.value = true; action.value = 'extract'; error.value = ''
  try { emit('extracted', await extractFlowComponent(props.draft.id, payload())) }
  catch (failure: unknown) { error.value = failure instanceof Error ? failure.message : '提取失败，原流程保持不变。' }
  finally { busy.value = false; action.value = '' }
}
</script>
<style scoped>
.extraction-panel { display: flex; flex-direction: column; gap: 16px; }
h2 { font-size: 15px; margin: 20px 0 12px; }
.help { margin: 0; color: var(--yc-color-text-secondary); font-size: 13px; line-height: 1.6; }
.actions { display: flex; flex-wrap: wrap; gap: 8px; margin-block: 20px 12px; }
.actions .el-button + .el-button { margin-left: 0; }
</style>
