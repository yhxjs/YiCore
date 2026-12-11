<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <section class="node-bindings" :aria-label="title">
    <h2>{{ title }}</h2>
    <p v-if="!Object.keys(schema.properties ?? {}).length" class="help">暂无需要填写的参数。</p>
    <ElFormItem v-for="(field, key) in schema.properties" :key="key">
      <template #label><span class="parameter-label"><span>{{ field.title || key }}<span v-if="schema.required?.includes(String(key))" class="required"> *</span><small v-if="field.title">{{ key }}</small></span><ElButton v-if="exposeInputs" link type="primary" :aria-label="`将${field.title || key}设为组件输入`" :disabled="isExposed(String(key))" @click="emit('expose', String(key))">{{ isExposed(String(key)) ? '已关联组件输入' : '设为组件输入' }}</ElButton></span></template>
      <FlowBindingEditor :model-value="inputs?.[String(key)]" :schema="field" :label="field.title || String(key)" :sources="sources" @update:model-value="emit('bind', String(key), $event)" />
      <p v-if="field.description" class="help">{{ field.description }}</p>
    </ElFormItem>
  </section>
</template>
<script setup lang="ts">
import type { FieldSchema } from '@/types/engine/field-schema'
import type { FlowBinding } from '@/types/engine/business-flow'
import type { SourceField } from './flow-model'
import FlowBindingEditor from './FlowBindingEditor.vue'
const props = withDefaults(defineProps<{ schema: FieldSchema; inputs?: Record<string, FlowBinding>; sources: SourceField[]; title?: string; exposeInputs?: boolean }>(), { title: '参数填写' })
const emit = defineEmits<{ bind: [key: string, value: FlowBinding | undefined]; expose: [key: string] }>()
const isExposed = (key: string) => props.inputs?.[key]?.kind === 'INPUT' && props.inputs[key]?.path?.length === 1 && props.inputs[key]?.path?.[0] === key
</script>
<style scoped>
h2 { font-size: 14px; margin: 18px 0 12px; }
.parameter-label { display: flex; justify-content: space-between; align-items: baseline; flex-wrap: wrap; gap: 4px 8px; width: 100%; }
.parameter-label small { margin-left: 6px; color: var(--yc-color-text-secondary); font-weight: normal; }
.required { color: var(--el-color-danger); }
.help { margin: 6px 0 0; color: var(--yc-color-text-secondary); font-size: 13px; line-height: 1.6; }
:deep(.el-form-item__label) { width: 100%; }
</style>
