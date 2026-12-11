<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <AuthShell>
    <template #title>初始化管理员</template>
    <template #description>首次使用，请创建管理员账号</template>
    <el-form
      ref="formRef"
      class="auth-form"
      :model="form"
      :rules="rules"
      label-position="top"
      @submit.prevent="onSubmit"
    >
      <el-form-item label="初始化凭证" prop="bootstrapToken" data-testid="bootstrap-token">
        <el-input
          v-model="form.bootstrapToken"
          type="password"
          show-password
          placeholder="输入初始化凭证"
          autocomplete="off"
        />
      </el-form-item>
      <el-form-item label="用户名" prop="username">
        <el-input v-model="form.username" placeholder="管理员用户名" autocomplete="username" />
      </el-form-item>
      <el-form-item label="密码" prop="password">
        <el-input
          v-model="form.password"
          type="password"
          show-password
          placeholder="至少 12 位"
          autocomplete="new-password"
        />
      </el-form-item>
      <el-form-item label="确认密码" prop="confirm">
        <el-input
          v-model="form.confirm"
          type="password"
          show-password
          placeholder="再次输入密码"
          autocomplete="new-password"
        />
      </el-form-item>
      <el-button
        class="auth-form__submit"
        type="primary"
        native-type="submit"
        :loading="loading"
        :aria-busy="loading"
      >
        完成初始化
      </el-button>
    </el-form>
  </AuthShell>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { initAdmin, clearAuthStatusCache } from '@/api/auth'
import AuthShell from './AuthShell.vue'

const router = useRouter()
const formRef = ref<FormInstance>()
const loading = ref(false)

const form = reactive({
  bootstrapToken: '',
  username: '',
  password: '',
  confirm: ''
})

const rules: FormRules = {
  bootstrapToken: [
    { required: true, message: '请输入初始化凭证', trigger: 'blur' }
  ],
  username: [
    { required: true, message: '请输入用户名', trigger: 'blur' },
    { min: 2, max: 32, message: '用户名长度 2–32', trigger: 'blur' }
  ],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { min: 12, max: 64, message: '密码长度至少 12 位', trigger: 'blur' }
  ],
  confirm: [
    { required: true, message: '请再次输入密码', trigger: 'blur' },
    {
      validator: (_r, v, cb) => {
        if (v !== form.password) cb(new Error('两次密码不一致'))
        else cb()
      },
      trigger: 'blur'
    }
  ]
}

async function onSubmit() {
  const ok = await formRef.value?.validate().catch(() => false)
  if (!ok) return
  loading.value = true
  try {
    await initAdmin(
      { username: form.username.trim(), password: form.password },
      form.bootstrapToken
    )
    clearAuthStatusCache()
    ElMessage.success('初始化成功，请登录')
    await router.replace('/login')
  } catch {
    // http 拦截器已 toast；此处兜底
  } finally {
    loading.value = false
  }
}
</script>
