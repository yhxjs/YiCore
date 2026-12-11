<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <section class="system-page">
    <header><div><h1>{{ title }}</h1><p>{{ description }}</p></div><div class="system-toolbar"><slot name="actions" /><ElButton :loading="loading" @click="$emit('refresh')">刷新</ElButton></div></header>
    <ElAlert v-if="error" :title="error" type="error" :closable="false" show-icon role="alert" />
    <div class="system-content"><slot /></div>
  </section>
</template>
<script setup lang="ts">
defineProps<{ title: string; description: string; loading?: boolean; error?: string }>()
defineEmits<{ refresh: [] }>()
</script>
<style scoped>
.system-page { display: flex; flex-direction: column; gap: 20px; min-width: 0; }
header { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 16px; }
h1 { margin: 0 0 8px; font-size: 22px; font-weight: 650; }
p { margin: 0; color: var(--yc-color-text-secondary); line-height: 1.6; }
.system-toolbar { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.system-content { padding: 20px; background: var(--yc-color-surface); border: 1px solid var(--yc-color-border); border-radius: var(--yc-radius-panel); min-width: 0; }
.system-content :deep(.el-pagination) { margin-top: 20px; justify-content: flex-end; flex-wrap: wrap; }
.system-content :deep(.el-tag) { margin: 2px 6px 2px 0; }
@media (max-width: 767px) {
  .system-content { padding: 12px; }
  .system-toolbar { width: 100%; }
  .system-toolbar :deep(.el-input), .system-toolbar :deep(.el-select) { width: 100% !important; }
  .system-toolbar :deep(.el-button + .el-button) { margin-left: 0; }
  .system-content :deep(.el-table__cell .cell) { overflow-wrap: anywhere; }
}
</style>
