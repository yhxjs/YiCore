<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div class="interaction-page">
    <ElCard class="art-table-card interaction-panel" shadow="never">
      <ElTabs v-model="activeTab" class="interaction-tabs" :before-leave="beforeTabLeave" @tab-change="handleTabChange">
        <ElTabPane label="使用方配置" name="consumers">
          <InteractionConsumersPanel :controller="controller" />
        </ElTabPane>
        <ElTabPane label="网关注册方" name="gateways" lazy>
          <GatewayProvidersPanel v-if="activeTab === 'gateways'" ref="gatewayPanel" />
        </ElTabPane>
        <ElTabPane v-if="controller.platformAdmin.value" label="我方全局密钥" name="global-keys">
          <InteractionGlobalKeysPanel :controller="controller" />
        </ElTabPane>
      </ElTabs>
    </ElCard>

    <InteractionKeyDialogs :controller="controller" />
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import InteractionConsumersPanel from './InteractionConsumersPanel.vue'
import GatewayProvidersPanel from './GatewayProvidersPanel.vue'
import InteractionGlobalKeysPanel from './InteractionGlobalKeysPanel.vue'
import InteractionKeyDialogs from './InteractionKeyDialogs.vue'
import { useInteractionConfig } from './use-interaction-config'

defineOptions({ name: 'EngineInteractionConfig' })

const controller = useInteractionConfig()
const gatewayPanel = ref<InstanceType<typeof GatewayProvidersPanel>>()
function beforeTabLeave() { return gatewayPanel.value?.requestLeave() ?? true }
const {
  activeTab,
  handleTabChange,
  oneTimePrivateKey,
  showGeneratedKey,
  confirmPrivateKeySaved,
  downloadDemo
} = controller

defineExpose({
  oneTimePrivateKey,
  showGeneratedKey,
  confirmPrivateKeySaved,
  downloadDemo
})
</script>

<style scoped src="./interaction-config.css" />
