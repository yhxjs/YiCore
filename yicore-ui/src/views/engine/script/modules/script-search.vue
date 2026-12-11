<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <form class="script-search" role="search" @submit.prevent="handleSearch">
    <div class="script-search__fields">
      <ElInput
        v-model="formData.scriptCode"
        clearable
        aria-label="搜索脚本 Code"
        placeholder="脚本 Code"
      >
        <template #prefix><ElIcon><Search /></ElIcon></template>
      </ElInput>
      <ElInput
        v-model="formData.scriptName"
        clearable
        aria-label="搜索脚本名称"
        placeholder="脚本名称"
      />
      <ElSelect
        v-model="formData.language"
        clearable
        aria-label="按脚本语言筛选"
        placeholder="全部语言"
      >
        <ElOption label="Groovy" value="groovy" />
        <ElOption label="JavaScript" value="js" />
      </ElSelect>
      <ElSelect
        v-model="formData.enable"
        clearable
        aria-label="按启用状态筛选"
        placeholder="全部状态"
      >
        <ElOption label="启用" :value="1" />
        <ElOption label="停用" :value="0" />
      </ElSelect>
    </div>
    <div class="script-search__actions">
      <ElButton native-type="button" :icon="RefreshLeft" @click="handleReset">重置</ElButton>
      <ElButton native-type="submit" type="primary" :icon="Search">搜索</ElButton>
    </div>
  </form>
</template>

<script setup lang="ts">
  import { RefreshLeft, Search } from '@element-plus/icons-vue'

  defineOptions({ name: 'ScriptSearch' })

  interface ScriptSearchModel {
    [key: string]: string | number | undefined
    scriptCode?: string
    scriptName?: string
    language?: string
    enable?: number
  }

  interface Props {
    modelValue: ScriptSearchModel
  }

  interface Emits {
    (e: 'update:modelValue', value: ScriptSearchModel): void
    (e: 'search', params: ScriptSearchModel): void
    (e: 'reset'): void
  }

  const props = defineProps<Props>()
  const emit = defineEmits<Emits>()

  const formData = computed({
    get: () => props.modelValue,
    set: (val) => emit('update:modelValue', val)
  })

  const handleSearch = () => {
    emit('search', formData.value)
  }

  const handleReset = () => {
    emit('reset')
  }
</script>

<style scoped>
  .script-search {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 10px 12px;
    border-bottom: 1px solid var(--yc-color-border);
    background: var(--yc-color-sidebar);
  }

  .script-search__fields {
    display: grid;
    grid-template-columns: minmax(150px, 1.2fr) minmax(150px, 1.2fr) 132px 132px;
    flex: 1 1 auto;
    gap: 8px;
    min-width: 0;
  }

  .script-search__actions {
    display: flex;
    flex: 0 0 auto;
    gap: 8px;
  }

  @media (max-width: 1100px) {
    .script-search {
      align-items: flex-end;
    }

    .script-search__fields {
      grid-template-columns: repeat(2, minmax(140px, 1fr));
    }
  }

  @media (max-width: 767px) {
    .script-search {
      align-items: stretch;
      flex-direction: column;
      padding: 10px;
    }

    .script-search__fields {
      grid-template-columns: 1fr 1fr;
    }

    .script-search__actions {
      display: grid;
      grid-template-columns: 1fr 1fr;
    }

    .script-search__actions :deep(.el-button) {
      min-height: 44px;
      margin: 0;
    }
  }

  @media (max-width: 420px) {
    .script-search__fields {
      grid-template-columns: 1fr;
    }
  }
</style>
