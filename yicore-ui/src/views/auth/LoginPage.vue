<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <AuthShell>
    <template #title>登录</template>
    <template #description>使用你的账号进入工作台</template>
    <el-alert
      v-if="authStatusUnavailable"
      class="auth-status-alert"
      title="认证服务暂时不可用"
      description="当前无法确认服务状态，请稍后重试。"
      type="warning"
      show-icon
      :closable="false"
    />
    <el-button
      v-if="authStatusUnavailable"
      class="auth-status-retry"
      plain
      :icon="Refresh"
      :loading="retryingStatus"
      :disabled="retryingStatus"
      :aria-busy="retryingStatus"
      @click="retryAuthStatus"
    >
      重试连接
    </el-button>
    <el-form
      ref="formRef"
      class="auth-form"
      :model="form"
      :rules="rules"
      label-position="top"
      @submit.prevent="onSubmit"
    >
      <el-form-item label="用户名" prop="username">
        <el-input v-model="form.username" placeholder="请输入用户名" autocomplete="username" />
      </el-form-item>
      <el-form-item label="密码" prop="password">
        <el-input
          v-model="form.password"
          type="password"
          show-password
          placeholder="请输入密码"
          autocomplete="current-password"
        />
      </el-form-item>
      <el-button
        class="auth-form__submit"
        type="primary"
        native-type="submit"
        :loading="loading"
        :aria-busy="loading"
      >
        登录
      </el-button>
      <p v-if="hasRedirect" class="auth-form__footnote">登录后返回原工作位置</p>
    </el-form>
  </AuthShell>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { safeRedirectPath } from '@/utils/url'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { Refresh } from '@element-plus/icons-vue'
import { clearAuthStatusCache, login } from '@/api/auth'
import { useUserStore } from '@/store/modules/user'
import AuthShell from './AuthShell.vue'

const router = useRouter()
const route = useRoute()
const userStore = useUserStore()
const formRef = ref<FormInstance>()
const loading = ref(false)
const retryingStatus = ref(false)
const hasRedirect = computed(
  () => typeof route.query.redirect === 'string' && route.query.redirect.length > 0
)
const authStatusUnavailable = computed(() => route.query.authStatus === 'unavailable')

const form = reactive({
  username: '',
  password: ''
})

const rules: FormRules = {
  username: [{ required: true, message: '请输入用户名', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }]
}

async function retryAuthStatus() {
  if (retryingStatus.value) return
  const target = safeRedirectPath(route.query.redirect, '/login')

  retryingStatus.value = true
  try {
    clearAuthStatusCache()
    await router.replace(target)
  } finally {
    retryingStatus.value = false
  }
}

async function onSubmit() {
  const ok = await formRef.value?.validate().catch(() => false)
  if (!ok) return
  loading.value = true
  try {
    const res = await login({
      username: form.username.trim(),
      password: form.password
    })
    userStore.setLoginStatus(true)
    userStore.setUserInfo({
      username: res.username,
      userId: res.userId
    })
    ElMessage.success('登录成功')
    await router.replace(res.mustChangePassword ? '/account/password' : safeRedirectPath(route.query.redirect, '/'))
  } catch {
    /* toast by interceptor */
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.auth-status-alert {
  margin-bottom: 14px;
}

.auth-status-retry {
  width: 100%;
  min-height: 44px;
  margin-bottom: 18px;
}
</style>
