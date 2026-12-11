<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <section>
    <h2>失败重试</h2>
    <ElFormItem label="最多重试次数"><ElInputNumber :model-value="Number(modelValue.maxRetries ?? 0)" aria-label="HTTP 最多重试次数" :min="0" :max="2" @update:model-value="patch({ maxRetries: $event ?? 0 })" /></ElFormItem>
    <ElFormItem v-if="Number(modelValue.maxRetries) > 0" label="重试间隔（毫秒）"><ElInputNumber :model-value="Number(modelValue.retryIntervalMs ?? 100)" aria-label="HTTP 重试间隔" :min="10" :max="1000" @update:model-value="patch({ retryIntervalMs: $event ?? 100 })" /></ElFormItem>
    <ElCheckbox :model-value="!!modelValue.idempotency" @update:model-value="enable(!!$event)">外部接口支持业务幂等键</ElCheckbox>
    <template v-if="policy">
      <ElFormItem label="幂等请求头"><ElInput :model-value="String(policy.header ?? '')" aria-label="幂等请求头" placeholder="Idempotency-Key" @update:model-value="setPolicy({ header: $event })" /></ElFormItem>
      <ElFormItem label="业务幂等键来源"><ElSelect :model-value="String(policy.inputField ?? '')" aria-label="业务幂等键来源" placeholder="选择必填文本输入字段" @update:model-value="setPolicy({ inputField: $event })"><ElOption v-for="field in fields" :key="field" :value="field" :label="field" /></ElSelect></ElFormItem>
    </template>
    <p class="help">仅网络故障、408、429 和可重试的服务端错误会重试；所有尝试共享超时预算。POST 重试必须由外部接口按幂等键去重，同一业务请求保持相同键值。非幂等操作保留 0 次重试。</p>
  </section>
</template>
<script setup lang="ts">
import { computed } from 'vue'
import type { FieldSchema } from '@/types/engine/field-schema'
const props = defineProps<{ modelValue: Record<string, unknown>; inputSchema: FieldSchema }>()
const emit = defineEmits<{ 'update:modelValue': [value: Record<string, unknown>] }>()
const policy = computed(() => props.modelValue.idempotency as Record<string, unknown> | undefined)
const fields = computed(() => (props.inputSchema.required ?? []).filter(name => props.inputSchema.properties?.[name]?.type === 'string'))
function patch(value: Record<string, unknown>) { emit('update:modelValue', { ...props.modelValue, ...value }) }
function setPolicy(value: Record<string, unknown>) { patch({ idempotency: { ...policy.value, ...value } }) }
function enable(value: boolean) { const next = { ...props.modelValue }; if (value) next.idempotency = { header: 'Idempotency-Key', inputField: '' }; else delete next.idempotency; emit('update:modelValue', next) }
</script>
<style scoped>h2 { font-size: 15px; margin: 20px 0 12px; } .help { color: var(--yc-color-text-secondary); line-height: 1.6; }</style>
