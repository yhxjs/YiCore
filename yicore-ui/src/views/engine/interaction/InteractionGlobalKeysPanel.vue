<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
          <ElAlert
            v-if="masterKeyUnavailable"
            class="master-key-alert"
            type="error"
            :closable="false"
            show-icon
            title="交互主密钥未配置"
            description="请先设置 YICORE_INTERACTION_MASTER_KEY，之后才能生成、导入或使用我方私钥。"
          />

          <ArtTableHeader
            :loading="globalKeyLoading"
            :total="globalKeys.length"
            @refresh="loadGlobalKeys"
          >
            <template #left>
              <div class="global-key-heading">
                <strong>全局密钥</strong>
                <span>使用方未配置专属密钥时按算法套件回退到这里</span>
              </div>
            </template>
          </ArtTableHeader>
          <ArtTable
            :loading="globalKeyLoading"
            :data="globalKeys"
            :columns="globalKeyColumns"
            :error="globalKeyError"
            @retry="loadGlobalKeys"
          >
            <template #cryptoSuite="{ row }">
              <div class="suite-cell">
                <ElTag size="small" effect="plain" :type="suiteTagType(row.cryptoSuite)">
                  {{ suiteLabel(row.cryptoSuite) }}
                </ElTag>
                <span>{{ suiteDescription(row.cryptoSuite) }}</span>
              </div>
            </template>
            <template #configured="{ row }">
              <span class="key-source" :class="row.configured ? 'is-consumer' : 'is-missing'">
                <span class="status-dot" aria-hidden="true" />
                {{ row.configured ? '已配置' : '未配置' }}
              </span>
            </template>
            <template #keyFingerprint="{ row }">
              <code class="fingerprint" :title="row.keyFingerprint || ''">
                {{ shortFingerprint(row.keyFingerprint) }}
              </code>
            </template>
            <template #operation="{ row }">
              <div class="interaction-row-actions global-key-actions">
                <ElButton
                  link
                  type="primary"
                  :icon="RefreshRight"
                  :loading="keyWriting"
                  :disabled="!canManage || !row.masterKeyConfigured || keyWriting"
                  @click="showGeneratedKey('GLOBAL', 'GLOBAL', row.cryptoSuite)"
                >
                  {{ row.configured ? '重新生成' : '生成' }}
                </ElButton>
                <ElButton
                  link
                  type="primary"
                  :icon="UploadFilled"
                  :disabled="!canManage || !row.masterKeyConfigured || keyWriting"
                  @click="openKeyImport(row)"
                >
                  导入
                </ElButton>
                <ElButton
                  v-if="row.configured"
                  link
                  type="primary"
                  :icon="Download"
                  @click="downloadPublicKey(row)"
                >
                  公钥
                </ElButton>
                <ElButton
                  v-if="row.configured"
                  link
                  type="danger"
                  :icon="Delete"
                  :disabled="!canManage || keyWriting || !!oneTimePrivateKey"
                  @click="removeKey(row)"
                >
                  删除
                </ElButton>
              </div>
            </template>
          </ArtTable>
</template>

<script setup lang="ts">
import {
  Delete,
  Download,
  RefreshRight,
  UploadFilled
} from '@element-plus/icons-vue'

import ArtTable from '@/components/ArtTable.vue'
import ArtTableHeader from '@/components/ArtTableHeader.vue'
import type { InteractionConfigController } from './use-interaction-config'

defineOptions({ name: 'InteractionGlobalKeysPanel' })

const props = defineProps<{ controller: InteractionConfigController }>()

const {
  canManage,
  masterKeyUnavailable,
  globalKeyLoading,
  globalKeys,
  loadGlobalKeys,
  globalKeyColumns,
  globalKeyError,
  keyWriting,
  oneTimePrivateKey,
  suiteTagType,
  suiteLabel,
  suiteDescription,
  shortFingerprint,
  showGeneratedKey,
  openKeyImport,
  downloadPublicKey,
  removeKey
} = props.controller
</script>

<style scoped src="./interaction-config.css" />
