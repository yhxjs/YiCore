<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <dl class="schema-summary">
    <template v-for="(field, name) in schema.properties" :key="name">
      <dt>{{ field.title || name }} <code v-if="field.title">{{ name }}</code></dt>
      <dd>
        {{ typeLabels[fieldType(field)] }}{{ schema.required?.includes(String(name)) ? ' · 必填' : ' · 可选' }}{{ nullableField(field) ? ' · 可空' : '' }}
        <span v-if="field.description"> — {{ field.description }}</span>
        <SchemaSummary v-if="fieldType(field) === 'object'" :schema="field" />
        <SchemaSummary v-else-if="fieldType(field) === 'array' && field.items && fieldType(field.items) === 'object'" :schema="field.items" />
      </dd>
    </template>
  </dl>
  <p v-if="!Object.keys(schema.properties || {}).length" class="empty">没有声明字段。</p>
</template>
<script setup lang="ts">
import { fieldType, nullableField, typeLabels, type FieldSchema } from '@/types/engine/field-schema'
defineProps<{ schema: FieldSchema }>()
</script>
<style scoped>
.schema-summary { margin: 0; display: grid; grid-template-columns: minmax(100px, 1fr) minmax(0, 2fr); gap: 10px 16px; font-size: 14px; line-height: 1.6; }
dt, dd { margin: 0; overflow-wrap: anywhere; }
dd, .empty, code { color: var(--yc-color-text-secondary); }
code { font-size: 12px; margin-left: 6px; }
.schema-summary .schema-summary { margin-top: 10px; }
@media (max-width: 480px) { .schema-summary { grid-template-columns: 1fr; gap: 6px; } dd { margin-bottom: 8px; } }
</style>
