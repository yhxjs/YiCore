<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <AuthShell>
    <template #title>服务暂不可用</template>
    <template #description>暂时无法连接服务，请稍后重试。</template>
    <el-button
      class="auth-retry"
      type="primary"
      :icon="Refresh"
      :loading="retrying"
      :disabled="retrying"
      :aria-busy="retrying"
      @click="retry"
    >
      重试
    </el-button>
  </AuthShell>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Refresh } from '@element-plus/icons-vue'
import { clearAuthStatusCache } from '@/api/auth'
import AuthShell from './AuthShell.vue'

const route = useRoute()
const router = useRouter()
const retrying = ref(false)

async function retry() {
  if (retrying.value) return
  const redirect = route.query.redirect
  const target = typeof redirect === 'string'
    && redirect.startsWith('/')
    && !redirect.startsWith('//')
    && router.resolve(redirect).name !== 'ServiceUnavailable'
    ? redirect
    : '/engine/flows'

  retrying.value = true
  try {
    clearAuthStatusCache()
    await router.replace(target)
  } finally {
    retrying.value = false
  }
}
</script>

<style scoped>
.auth-retry {
  width: 100%;
  min-height: 44px;
}
</style>
