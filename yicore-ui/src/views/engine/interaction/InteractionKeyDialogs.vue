<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
    <ElDialog
      v-model="keyDialogVisible"
      class="key-dialog"
      :title="keyDialogTitle"
      width="min(620px, calc(100vw - 24px))"
      append-to-body
      destroy-on-close
      @closed="resetKeyDialog"
    >
      <template #header>
        <div class="drawer-heading">
          <strong>{{ keyDialogTitle }}</strong>
          <span>{{ keyDialogSubtitle }}</span>
        </div>
      </template>

      <div v-loading="keyStatusLoading" class="key-dialog-body">
        <div class="key-status-strip">
          <span class="key-source" :class="keyStatus?.configured ? 'is-consumer' : 'is-missing'">
            <span class="status-dot" aria-hidden="true" />
            {{ keyStatus?.configured ? '已配置专属密钥' : keyFallbackDescription }}
          </span>
          <code v-if="keyStatus?.keyFingerprint" class="fingerprint">
            {{ shortFingerprint(keyStatus.keyFingerprint) }}
          </code>
        </div>

        <ElAlert
          v-if="keyStatus && !keyStatus.masterKeyConfigured"
          type="error"
          :closable="false"
          show-icon
          title="交互主密钥未配置，当前不能写入私钥"
        />

        <div v-if="keyImportVisible" class="key-import-form">
          <ElForm label-position="top">
            <ElFormItem label="我方公钥">
              <ElInput
                v-model="keyImportForm.publicKeyPem"
                type="textarea"
                :rows="6"
                class="pem-input"
                placeholder="-----BEGIN PUBLIC KEY-----"
                spellcheck="false"
              />
            </ElFormItem>
            <ElFormItem label="我方私钥">
              <ElInput
                v-model="keyImportForm.privateKeyPem"
                type="textarea"
                :rows="7"
                class="pem-input"
                placeholder="-----BEGIN PRIVATE KEY-----"
                spellcheck="false"
              />
            </ElFormItem>
          </ElForm>
        </div>
      </div>

      <template #footer>
        <div class="dialog-footer">
          <ElButton @click="keyDialogVisible = false">关闭</ElButton>
          <template v-if="keyImportVisible">
            <ElButton @click="keyImportVisible = false">返回</ElButton>
            <ElButton type="primary" :loading="keyWriting" @click="submitKeyImport">确认导入</ElButton>
          </template>
          <template v-else>
            <ElButton
              v-if="keyStatus?.configured"
              data-testid="delete-consumer-key"
              type="danger"
              plain
              :icon="Delete"
              :loading="keyWriting"
              @click="removeCurrentConsumerKey"
            >
              删除专属密钥
            </ElButton>
            <ElButton
              :icon="UploadFilled"
              :disabled="keyStatus ? !keyStatus.masterKeyConfigured : true"
              @click="keyImportVisible = true"
            >
              导入密钥
            </ElButton>
            <ElButton
              type="primary"
              :icon="RefreshRight"
              :loading="keyWriting"
              :disabled="keyStatus ? !keyStatus.masterKeyConfigured : true"
              @click="generateCurrentConsumerKey"
            >
              {{ keyStatus?.configured ? '重新生成' : '随机生成' }}
            </ElButton>
          </template>
        </div>
      </template>
    </ElDialog>

    <ElDialog
      v-model="keyImportDialogVisible"
      class="key-dialog"
      width="min(620px, calc(100vw - 24px))"
      append-to-body
      destroy-on-close
      title="导入我方全局密钥"
      @closed="resetGlobalImport"
    >
      <ElAlert
        class="import-alert"
        type="warning"
        :closable="false"
        show-icon
        title="导入后立即替换当前密钥，请确认调用方已准备好对应公钥"
      />
      <ElForm label-position="top">
        <ElFormItem label="算法套件">
          <ElInput :model-value="suiteLabel(globalImportSuite)" disabled />
        </ElFormItem>
        <ElFormItem label="我方公钥">
          <ElInput
            v-model="keyImportForm.publicKeyPem"
            type="textarea"
            :rows="6"
            class="pem-input"
            placeholder="-----BEGIN PUBLIC KEY-----"
            spellcheck="false"
          />
        </ElFormItem>
        <ElFormItem label="我方私钥">
          <ElInput
            v-model="keyImportForm.privateKeyPem"
            type="textarea"
            :rows="7"
            class="pem-input"
            placeholder="-----BEGIN PRIVATE KEY-----"
            spellcheck="false"
          />
        </ElFormItem>
      </ElForm>
      <template #footer>
        <div class="dialog-footer">
          <ElButton @click="keyImportDialogVisible = false">取消</ElButton>
          <ElButton type="primary" :loading="keyWriting" @click="submitGlobalKeyImport">确认导入</ElButton>
        </div>
      </template>
    </ElDialog>

    <ElDialog
      v-model="privateKeyDialogVisible"
      class="private-key-dialog"
      title="立即保存私钥"
      width="min(720px, calc(100vw - 24px))"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="false"
      :show-close="false"
      :before-close="blockPrivateKeyClose"
    >
      <template #header>
        <div class="private-key-heading">
          <span class="private-key-heading__icon" aria-hidden="true"><ElIcon><WarningFilled /></ElIcon></span>
          <span>
            <strong>立即保存私钥</strong>
            <small>关闭后无法再次查看，YiCore 不会在查询接口中返回此内容</small>
          </span>
        </div>
      </template>
      <ElInput
        :model-value="oneTimePrivateKey"
        type="textarea"
        :rows="14"
        readonly
        resize="none"
        class="pem-input one-time-key"
        aria-label="一次性私钥"
        spellcheck="false"
      />
      <div class="private-key-actions">
        <ElButton :icon="CopyDocument" @click="copyPrivateKey">复制私钥</ElButton>
        <ElButton :icon="Download" @click="downloadPrivateKey">下载 PEM</ElButton>
      </div>
      <template #footer>
        <ElButton type="primary" @click="confirmPrivateKeySaved">我已安全保存</ElButton>
      </template>
    </ElDialog>
</template>

<script setup lang="ts">
import {
  CopyDocument,
  Delete,
  Download,
  RefreshRight,
  UploadFilled,
  WarningFilled
} from '@element-plus/icons-vue'

import type { InteractionConfigController } from './use-interaction-config'

defineOptions({ name: 'InteractionKeyDialogs' })

const props = defineProps<{ controller: InteractionConfigController }>()

const {
  keyDialogVisible,
  resetKeyDialog,
  keyDialogTitle,
  keyDialogSubtitle,
  keyStatusLoading,
  keyStatus,
  keyFallbackDescription,
  shortFingerprint,
  keyImportVisible,
  keyImportForm,
  keyWriting,
  submitKeyImport,
  removeCurrentConsumerKey,
  generateCurrentConsumerKey,
  keyImportDialogVisible,
  resetGlobalImport,
  globalImportSuite,
  suiteLabel,
  submitGlobalKeyImport,
  privateKeyDialogVisible,
  oneTimePrivateKey,
  blockPrivateKeyClose,
  copyPrivateKey,
  downloadPrivateKey,
  confirmPrivateKeySaved
} = props.controller
</script>

<style scoped src="./interaction-config.css" />
