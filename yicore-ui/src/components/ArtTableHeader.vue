<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div class="art-table-header">
    <div class="art-table-header__left">
      <slot name="left" />
      <span v-if="props.total != null" class="art-table-header__count">
        共 {{ props.total }} 条
      </span>
    </div>
    <div class="art-table-header__right">
      <ElTooltip
        v-if="showSearchBar != null"
        :content="showSearchBar ? '隐藏筛选条件' : '显示筛选条件'"
      >
        <ElButton
          class="art-table-header__icon-button"
          text
          :type="showSearchBar ? 'primary' : 'default'"
          :aria-label="showSearchBar ? '隐藏筛选条件' : '显示筛选条件'"
          :aria-pressed="showSearchBar"
          @click="toggleSearch"
        >
          <ElIcon><Search /></ElIcon>
        </ElButton>
      </ElTooltip>
      <ElTooltip content="刷新列表">
        <ElButton
          class="art-table-header__icon-button"
          text
          :loading="!!loading"
          :disabled="!!loading"
          aria-label="刷新列表"
          @click="emit('refresh')"
        >
          <ElIcon v-if="!loading"><RefreshRight /></ElIcon>
        </ElButton>
      </ElTooltip>
      <slot />
    </div>
  </div>
</template>

<script setup lang="ts">
import { RefreshRight, Search } from '@element-plus/icons-vue'

defineOptions({ name: 'ArtTableHeader' })

const props = defineProps<{
  loading?: boolean
  showSearchBar?: boolean | null
  total?: number
}>()

const emit = defineEmits<{
  (e: 'refresh'): void
  (e: 'update:showSearchBar', value: boolean): void
}>()

function toggleSearch() {
  if (props.showSearchBar == null) return
  emit('update:showSearchBar', !props.showSearchBar)
}
</script>

<style scoped>
.art-table-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px 12px;
  min-height: 44px;
  margin-bottom: 8px;
}

.art-table-header__left,
.art-table-header__right {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.art-table-header__left {
  flex: 1 1 auto;
}

.art-table-header__right {
  flex: 0 0 auto;
}

.art-table-header__count {
  color: var(--yc-color-text-muted);
  font-size: 12px;
  white-space: nowrap;
}

.art-table-header__icon-button {
  width: 34px;
  height: 34px;
  margin: 0;
}

@media (max-width: 767px) {
  .art-table-header {
    align-items: flex-start;
  }

  .art-table-header__left {
    flex-wrap: wrap;
  }

  .art-table-header__left :deep(.el-button) {
    min-width: 44px;
    min-height: 44px;
  }

  .art-table-header__icon-button {
    width: 44px;
    height: 44px;
  }
}
</style>
