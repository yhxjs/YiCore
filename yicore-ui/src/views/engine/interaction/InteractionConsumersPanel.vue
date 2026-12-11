<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
          <div class="interaction-filters" role="search" aria-label="使用方筛选">
            <ElInput
              v-model="query.consumerCode"
              clearable
              placeholder="使用方编码"
              aria-label="使用方编码"
              @keyup.enter="searchConsumers"
            />
            <ElInput
              v-model="query.consumerName"
              clearable
              placeholder="使用方名称"
              aria-label="使用方名称"
              @keyup.enter="searchConsumers"
            />
            <ElSelect v-model="query.cryptoSuite" clearable placeholder="请选择算法套件"
              aria-label="算法套件">
              <ElOption label="国际算法（RSA / AES）" value="RSA_AES" />
              <ElOption label="国密算法（SM2 / SM4）" value="SM2_SM4" />
            </ElSelect>
            <ElSelect v-model="query.enable" clearable placeholder="请选择状态" aria-label="状态">
              <ElOption label="启用" :value="1" />
              <ElOption label="停用" :value="0" />
            </ElSelect>
            <div class="interaction-filter-actions">
              <ElButton :icon="Search" :loading="consumerLoading" @click="searchConsumers">
                查询
              </ElButton>
              <ElButton @click="resetConsumerQuery">重置</ElButton>
              <ElButton
                data-testid="add-consumer"
                type="primary"
                :icon="Plus"
                v-if="canManage"
                @click="openAddConsumer"
              >
                新增使用方
              </ElButton>
            </div>
          </div>

          <ArtTable
            :loading="consumerLoading"
            :data="consumers"
            :columns="consumerColumns"
            :pagination="consumerPage"
            :error="consumerError"
            @retry="loadConsumers"
            @pagination:current-change="changeConsumerPage"
            @pagination:size-change="changeConsumerSize"
          >
            <template #identity="{ row }">
              <div class="consumer-identity">
                <strong>{{ row.consumerName }}</strong>
                <code>{{ row.consumerCode }}</code>
              </div>
            </template>
            <template #cryptoSuite="{ row }">
              <ElTag size="small" effect="plain" :type="suiteTagType(row.cryptoSuite)">
                {{ suiteLabel(row.cryptoSuite) }}
              </ElTag>
            </template>
            <template #callbackOrigin="{ row }">
              <span class="callback-origin" :title="row.callbackOrigin">
                {{ row.callbackOrigin }}
              </span>
            </template>
            <template #ownKeySource="{ row }">
              <span class="key-source" :class="`is-${String(row.ownKeySource).toLowerCase()}`">
                <span class="status-dot" aria-hidden="true" />
                {{ keySourceLabel(row.ownKeySource) }}
              </span>
            </template>
            <template #enable="{ row }">
              <ElSwitch
                :disabled="!canManage"
                :model-value="row.enable === 1"
                :loading="enablingConsumerId === row.id"
                :aria-label="`${row.consumerName}运行状态`"
                @change="value => changeConsumerEnabled(row, value ? 1 : 0)"
              />
            </template>
            <template #operation="{ row }">
              <div class="interaction-row-actions">
                <ElButton link type="primary" :icon="EditPen" v-if="canManage" @click="openEditConsumer(row)">
                  编辑
                </ElButton>
                <ElButton link type="primary" :icon="Key" v-if="canManage" @click="openConsumerKey(row)">
                  密钥
                </ElButton>
                <ElDropdown v-if="canManage"
                  trigger="click"
                  :disabled="demoBlockedReason(row) !== ''"
                  @command="language => downloadDemo(row, language)"
                >
                  <ElButton
                    link
                    type="primary"
                    :icon="Download"
                    :disabled="demoBlockedReason(row) !== ''"
                    :title="demoBlockedReason(row) || undefined"
                  >
                    Demo<ElIcon class="el-icon--right"><ArrowDown /></ElIcon>
                  </ElButton>
                  <template #dropdown>
                    <ElDropdownMenu>
                      <ElDropdownItem
                        v-for="language in demoLanguages"
                        :key="language.value"
                        :command="language.value"
                      >
                        {{ language.label }}
                      </ElDropdownItem>
                    </ElDropdownMenu>
                  </template>
                </ElDropdown>
                <ElButton link type="danger" :icon="Delete" v-if="canManage" @click="removeConsumer(row)">
                  删除
                </ElButton>
              </div>
            </template>
          </ArtTable>
    <ElDrawer
      v-model="consumerDrawerVisible"
      class="interaction-drawer"
      :title="consumerDrawerMode === 'add' ? '新增使用方' : '编辑使用方'"
      :size="drawerSize"
      append-to-body
      destroy-on-close
      @closed="handleConsumerDrawerClosed"
    >
      <template #header>
        <div class="drawer-heading">
          <strong>{{ consumerDrawerMode === 'add' ? '新增使用方' : '编辑使用方' }}</strong>
          <span>配置身份、可执行流程、公钥和回调域名</span>
        </div>
      </template>

      <ElForm
        ref="consumerFormRef"
        :model="consumerForm"
        :rules="consumerRules"
        :disabled="consumerSubmitting || !canManage"
        label-position="top"
        class="interaction-form"
      >
        <section class="form-section form-section--first">
          <div class="form-section-heading">
            <strong>使用方身份</strong>
            <span>编码创建后不可修改</span>
          </div>
          <div class="form-grid">
            <ElFormItem label="使用方编码" prop="consumerCode">
              <ElInput
                v-model="consumerForm.consumerCode"
                :disabled="consumerDrawerMode === 'edit' || consumerSubmitting || !canManage"
                maxlength="64"
                placeholder="例如 settlement"
              />
            </ElFormItem>
            <ElFormItem label="使用方名称" prop="consumerName">
              <ElInput v-model="consumerForm.consumerName" maxlength="128" placeholder="业务系统名称" />
            </ElFormItem>
          </div>
          <div class="form-grid form-grid--suite">
            <ElFormItem label="算法套件" prop="cryptoSuite">
              <ElRadioGroup v-model="consumerForm.cryptoSuite">
                <ElRadioButton value="RSA_AES">RSA / AES</ElRadioButton>
                <ElRadioButton value="SM2_SM4">SM2 / SM4</ElRadioButton>
              </ElRadioGroup>
            </ElFormItem>
            <ElFormItem label="运行状态">
              <div class="switch-field">
                <ElSwitch
                  :disabled="consumerSubmitting || !canManage"
                  :model-value="consumerForm.enable === 1"
                  aria-label="使用方运行状态"
                  @change="value => consumerForm.enable = value ? 1 : 0"
                />
                <span>{{ consumerForm.enable === 1 ? '启用' : '停用' }}</span>
              </div>
            </ElFormItem>
          </div>
          <ElFormItem label="执行环境" prop="environmentCode">
            <ElSelect v-model="consumerForm.environmentCode" aria-label="Webhook 执行环境" style="width: 100%">
              <ElOption label="开发" value="development" />
              <ElOption label="测试" value="test" />
              <ElOption label="生产" value="production" />
            </ElSelect>
          </ElFormItem>
        </section>

        <section class="form-section">
          <div class="form-section-heading">
            <strong>回调边界</strong>
            <span>Webhook 只传 API 路径，域名固定使用此配置</span>
          </div>
          <ElFormItem label="回调域名" prop="callbackOrigin">
            <ElInput
              v-model="props.controller.consumerForm.callbackOrigin"
              placeholder="https://api.example.com"
              inputmode="url"
            />
            <span class="field-help">仅允许 HTTPS origin，不包含 API 路径、查询参数或片段</span>
          </ElFormItem>
        </section>

        <section class="form-section">
          <div class="form-section-heading form-section-heading--action">
            <span>
              <strong>使用方验签公钥</strong>
              <small>只保存公钥，平台不会生成或接触使用方私钥</small>
            </span>
            <ElUpload
              :disabled="consumerSubmitting || !canManage"
              :auto-upload="false"
              :show-file-list="false"
              accept=".pem,.key,.txt"
              :on-change="readConsumerPublicKey"
            >
              <ElButton :icon="UploadFilled" :disabled="consumerSubmitting || !canManage">读取文件</ElButton>
            </ElUpload>
          </div>
          <ElFormItem prop="consumerPublicKey">
            <ElInput
              v-model="props.controller.consumerForm.consumerPublicKey"
              type="textarea"
              :rows="10"
              resize="vertical"
              class="pem-input"
              placeholder="-----BEGIN PUBLIC KEY-----"
              spellcheck="false"
              aria-label="使用方验签公钥"
            />
          </ElFormItem>
        </section>
        <section class="form-section">
          <div class="form-section-heading"><strong>可执行流程</strong><span>仅允许调用已授权流程；停用或撤权后，排队请求也会被拒绝。</span></div>
          <ElFormItem label="授权流程" :error="props.controller.flowChoiceError.value">
            <ElSelect v-model="props.controller.consumerForm.allowedChainCodes" multiple filterable remote :remote-method="props.controller.searchFlowChoices"
              :loading="props.controller.flowChoicesLoading.value" :disabled="!props.controller.canDelegateFlows.value || consumerSubmitting"
              placeholder="搜索并选择允许执行的流程" aria-label="授权流程" style="width:100%" @visible-change="open => open && props.controller.searchFlowChoices()">
              <ElOption v-for="code in props.controller.consumerForm.allowedChainCodes.filter(code => !props.controller.flowChoices.value.some(flow => flow.code === code))" :key="code" :label="code" :value="code" />
              <ElOption v-for="flow in props.controller.flowChoices.value" :key="flow.code" :label="flow.name" :value="flow.code" />
            </ElSelect>
          </ElFormItem>
          <p v-if="!props.controller.canDelegateFlows.value">需要流程执行权限才能新增授权。</p>
          <p v-else-if="!props.controller.consumerForm.allowedChainCodes.length">尚未授权流程，此使用方暂时不能发起执行。</p>
        </section>
      </ElForm>

      <template #footer>
        <div class="drawer-footer">
          <ElButton @click="consumerDrawerVisible = false">取消</ElButton>
          <ElButton type="primary" :loading="consumerSubmitting" v-if="canManage" @click="submitConsumer">
            保存
          </ElButton>
        </div>
      </template>
    </ElDrawer>
</template>

<script setup lang="ts">
import {
  ArrowDown,
  Delete,
  Download,
  EditPen,
  Key,
  Plus,
  Search,
  UploadFilled
} from '@element-plus/icons-vue'

import ArtTable from '@/components/ArtTable.vue'
import type { InteractionConfigController } from './use-interaction-config'

defineOptions({ name: 'InteractionConsumersPanel' })

const props = defineProps<{ controller: InteractionConfigController }>()

const {
  canManage,
  drawerSize,
  query,
  consumerLoading,
  searchConsumers,
  resetConsumerQuery,
  openAddConsumer,
  consumers,
  consumerColumns,
  consumerPage,
  consumerError,
  loadConsumers,
  changeConsumerPage,
  changeConsumerSize,
  suiteTagType,
  suiteLabel,
  keySourceLabel,
  enablingConsumerId,
  changeConsumerEnabled,
  openEditConsumer,
  openConsumerKey,
  demoBlockedReason,
  demoLanguages,
  downloadDemo,
  removeConsumer,
  consumerDrawerVisible,
  handleConsumerDrawerClosed,
  consumerDrawerMode,
  consumerFormRef,
  consumerForm,
  consumerRules,
  readConsumerPublicKey,
  consumerSubmitting,
  submitConsumer
} = props.controller
</script>

<style scoped src="./interaction-config.css" />
