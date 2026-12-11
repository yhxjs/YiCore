<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <ElDrawer
    v-model="visible"
    class="trace-detail-drawer"
    :size="drawerSize"
    append-to-body
    :destroy-on-close="true"
    :with-header="false"
  >
    <TraceDetailPanel
      :detail="detail"
      :loading="loading"
      :error="error"
      show-close
      @retry="emit('retry')"
      @close="visible = false"
    />
  </ElDrawer>
</template>

<script setup lang="ts">
  import { ElDrawer } from 'element-plus'
  import { useMediaQuery } from '@vueuse/core'
  import type { YcTraceDetailVO } from '@/api/engine/trace'
  import TraceDetailPanel from './trace-detail-panel.vue'

  defineOptions({ name: 'TraceDetailDrawer' })

  const visible = defineModel<boolean>({ default: false })
  withDefaults(defineProps<{
    detail: YcTraceDetailVO | null
    loading: boolean
    error?: string | null
  }>(), {
    error: null
  })
  const emit = defineEmits<{
    (event: 'retry'): void
  }>()

  const isMobile = useMediaQuery('(max-width: 767px)')
  const drawerSize = computed(() => (isMobile.value ? '100%' : 'min(720px, 100%)'))
</script>

<style>
  .trace-detail-drawer .el-drawer__body {
    min-width: 0;
    padding: 0;
    overflow: hidden;
  }
</style>
