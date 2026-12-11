<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <ElDialog v-model="visible" :title="decisionTable ? '新建决策表' : '新建业务组件'" width="min(520px, 94vw)" :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy">
    <p class="help">{{ decisionTable ? '创建独立版本化决策表。规则输入和输出会形成固定调用契约。' : '命名后进入规则画布，配置数据获取、清洗、判断与处理逻辑。入口与出口定义组件公开的输入输出。' }}</p>
    <ElAlert v-if="error" :title="error" type="error" :closable="false" role="alert" />
    <ElForm ref="formRef" :model="form" label-position="top" :disabled="busy" @submit.prevent="create">
      <ElFormItem label="组件名称" prop="name" :rules="[{ required: true, whitespace: true, message: '请输入组件名称' }]"><ElInput v-model="form.name" maxlength="128" placeholder="例如客户信息标准化" /></ElFormItem>
      <ElFormItem label="组件编码" prop="code" :rules="[{ required: true, pattern: /^[A-Za-z][A-Za-z0-9_-]{0,127}$/, message: '以字母开头，仅含字母、数字、横线或下划线' }]"><ElInput v-model="form.code" maxlength="128" placeholder="例如 customer-profile" /></ElFormItem>
      <ElFormItem label="组件说明"><ElInput v-model="form.description" type="textarea" :rows="2" maxlength="1000" /></ElFormItem>
      <ElFormItem v-if="!decisionTable" label="分类"><ElInput v-model="form.category" maxlength="64" placeholder="例如客户、订单、数据处理" /></ElFormItem>
    </ElForm>
    <template #footer><ElButton :disabled="busy" @click="visible = false">取消</ElButton><ElButton type="primary" :loading="busy" @click="create">创建并编排规则</ElButton></template>
  </ElDialog>
</template>
<script setup lang="ts">
import { reactive, ref } from 'vue'
import type { FormInstance } from 'element-plus'
import { saveComponentDraft } from '@/api/engine/business-component'
import { emptyFlow } from '../flow/flow-model'
import { compileDecisionTable, emptyDecisionTable } from '../flow/decision-table'
const props = defineProps<{ decisionTable?: boolean }>()
const emit = defineEmits<{ created: [id: string] }>()
const visible = ref(false), busy = ref(false), error = ref(''), formRef = ref<FormInstance>()
const form = reactive({ name: '', code: '', description: '', category: '' })
function open() { Object.assign(form, { name: '', code: '', description: '', category: props.decisionTable ? 'DECISION_TABLE' : '' }); error.value = ''; visible.value = true; formRef.value?.clearValidate() }
async function create() {
  if (busy.value || !await formRef.value?.validate().catch(() => false)) return
  busy.value = true; error.value = ''
  try {
    let document = emptyFlow()
    if (props.decisionTable) document = compileDecisionTable(document, emptyDecisionTable())
    else document.nodes.forEach(node => { node.name = node.kind === 'START' ? '组件输入' : '组件输出' })
    const id = await saveComponentDraft(undefined, { ...form, document })
    visible.value = false; emit('created', id)
  } catch (failure) { error.value = failure instanceof Error ? failure.message : '组件创建失败，请重试。' }
  finally { busy.value = false }
}
defineExpose({ open })
</script>
<style scoped>.help { color: var(--yc-color-text-secondary); line-height: 1.6; margin: 0 0 20px; } .el-alert { margin-bottom: 16px; }</style>
