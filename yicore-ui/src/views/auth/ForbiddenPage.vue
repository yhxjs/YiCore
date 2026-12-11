<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <ElResult icon="info" title="暂无访问权限" sub-title="请联系管理员分配角色和资源权限。授权后可刷新权限继续使用。">
    <template #extra>
      <ElAlert v-if="error" :title="error" type="error" :closable="false" />
      <ElButton type="primary" :loading="loading" @click="refresh">刷新权限</ElButton>
      <ElButton :loading="user.loggingOut" @click="user.logOut()">退出登录</ElButton>
    </template>
  </ElResult>
</template>
<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { useUserStore } from '@/store/modules/user'
const user = useUserStore()
const router = useRouter()
const loading = ref(false)
const error = ref('')
async function refresh() {
  loading.value = true
  error.value = ''
  try { await user.loadSession(); await router.replace('/') }
  catch { error.value = '权限暂时无法加载，请稍后重试。' }
  finally { loading.value = false }
}
</script>
