<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <section class="password-page">
    <h1>修改密码</h1>
    <p>{{ user.session?.mustChangePassword ? '请先修改初始密码，再开始使用工作台。' : '修改后将退出当前账号的所有会话，请使用新密码重新登录。' }}</p>
    <ElForm label-position="top" @submit.prevent="submit">
      <ElFormItem label="当前密码"><ElInput v-model="current" type="password" show-password autocomplete="current-password" /></ElFormItem>
      <ElFormItem label="新密码"><ElInput v-model="password" type="password" show-password autocomplete="new-password" /></ElFormItem>
      <p class="password-help">至少 12 个字符，最多 72 个 UTF-8 字节；请勿使用登录名或常见密码。</p>
      <ElFormItem label="确认新密码"><ElInput v-model="confirm" type="password" show-password autocomplete="new-password" /></ElFormItem>
      <ElAlert v-if="error" :title="error" type="error" :closable="false" role="alert" />
      <ElButton type="primary" native-type="submit" :loading="saving">保存密码并重新登录</ElButton>
    </ElForm>
  </section>
</template>
<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { changePassword } from '@/api/system'
import { useUserStore } from '@/store/modules/user'
const user = useUserStore()
const router = useRouter()
const current = ref('')
const password = ref('')
const confirm = ref('')
const saving = ref(false)
const error = ref('')
async function submit() {
  if (saving.value) return
  error.value = ''
  if (!current.value || password.value.length < 12 || new TextEncoder().encode(password.value).length > 72) {
    error.value = '请填写当前密码，并设置符合长度要求的新密码。'; return
  }
  if (password.value !== confirm.value) { error.value = '两次输入的新密码不一致。'; return }
  saving.value = true
  try {
    await changePassword(current.value, password.value)
    current.value = password.value = confirm.value = ''
    user.expireSession()
    await router.replace('/login')
  } catch (failure: unknown) { error.value = failure instanceof Error ? failure.message : '密码修改失败，请重试。' }
  finally { saving.value = false }
}
</script>
<style scoped>
.password-page { max-width: 480px; margin: 32px auto; }
h1 { font-size: 24px; margin-bottom: 12px; }
p { color: var(--yc-color-text-secondary); line-height: 1.6; }
.password-help { font-size: 13px; margin: -8px 0 20px; }
.el-alert { margin-bottom: 16px; }
</style>
