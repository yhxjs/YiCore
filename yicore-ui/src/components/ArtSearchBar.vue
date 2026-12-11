<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <section class="art-search-bar" aria-label="筛选条件">
    <ElForm
      :model="model"
      class="art-search-bar__form"
      label-position="top"
      @submit.prevent
    >
      <ElFormItem
        v-for="item in visibleItems"
        :key="item.key"
        :label="typeof item.label === 'string' ? item.label : ''"
        class="art-search-bar__item"
      >
        <ElSelect
          v-if="item.type === 'select'"
          :model-value="selectValue(item.key)"
          placeholder="请选择"
          v-bind="item.props || {}"
          clearable
          class="art-search-bar__control"
          @update:model-value="value => updateField(item.key, value)"
        >
          <ElOption
            v-for="opt in item.props?.options || []"
            :key="String(opt.value)"
            :label="opt.label"
            :value="opt.value"
          />
        </ElSelect>
        <ElDatePicker
          v-else-if="item.type === 'datetimerange' || item.type === 'daterange' || item.type === 'datetime' || item.type === 'date'"
          :model-value="dateValue(item.key)"
          v-bind="item.props || {}"
          :type="item.type"
          :single-panel="isMobile"
          :popper-options="isMobile ? { modifiers: [{ name: 'preventOverflow', options: { altAxis: true, tether: false, padding: 12 } }] } : undefined"
          class="art-search-bar__control"
          @update:model-value="value => updateField(item.key, value)"
        />
        <ElInput
          v-else
          :model-value="inputValue(item.key)"
          v-bind="item.props || {}"
          clearable
          class="art-search-bar__control"
          @update:model-value="value => updateField(item.key, value)"
        />
      </ElFormItem>
      <ElFormItem class="art-search-bar__actions">
        <ElButton class="art-search-bar__reset" @click="emit('reset')">重置</ElButton>
        <ElButton class="art-search-bar__submit" type="primary" @click="emit('search')">
          查询
        </ElButton>
      </ElFormItem>
    </ElForm>
  </section>
</template>

<script setup lang="ts">
  import { computed } from 'vue'
  import { useMediaQuery } from '@vueuse/core'
  import type { SearchFormItem, SearchModel } from '@/types/common/ui'
  const isMobile = useMediaQuery('(max-width: 767px)')

  defineOptions({ name: 'ArtSearchBar' })

  const props = withDefaults(
    defineProps<{
      modelValue?: SearchModel
      items?: SearchFormItem[]
    }>(),
    {
      modelValue: () => ({}),
      items: () => []
    }
  )

  const emit = defineEmits<{
    (e: 'update:modelValue', value: SearchModel): void
    (e: 'search'): void
    (e: 'reset'): void
  }>()

  const model = computed({
    get: () => props.modelValue,
    set: (v) => emit('update:modelValue', v)
  })

  const visibleItems = computed(() => props.items.filter((i) => !i.hidden))

  type DateValue = string | number | Date | string[] | number[] | Date[] | undefined
  type SelectValue = string | number | boolean | object | undefined

  const selectValue = (key: string): SelectValue => {
    const value = model.value[key]
    return typeof value === 'string'
      || typeof value === 'number'
      || typeof value === 'boolean'
      || (value != null && typeof value === 'object')
      ? value
      : undefined
  }

  const dateValue = (key: string): DateValue => {
    const value = model.value[key]
    if (typeof value === 'string' || typeof value === 'number' || value instanceof Date) return value
    if (Array.isArray(value)
        && value.every(item => typeof item === 'string'
          || typeof item === 'number'
          || item instanceof Date)) {
      return value as string[] | number[] | Date[]
    }
    return undefined
  }

  const inputValue = (key: string): string | number => {
    const value = model.value[key]
    return typeof value === 'string' || typeof value === 'number' ? value : ''
  }

  const updateField = (key: string, value: unknown): void => {
    model.value = { ...model.value, [key]: value }
  }
</script>

<style scoped>
.art-search-bar {
  padding: 12px;
  border: 1px solid var(--yc-color-border);
  border-radius: var(--yc-radius-panel);
  background: var(--yc-color-surface);
}

.art-search-bar__form {
  display: flex;
  align-items: flex-end;
  gap: 8px 12px;
  flex-wrap: wrap;
}

.art-search-bar__item {
  min-width: 180px;
  flex: 1 1 200px;
  margin: 0;
}

.art-search-bar__control {
  width: 100%;
}

.art-search-bar__actions {
  flex: 0 0 auto;
  margin: 0 0 1px auto;
}

@media (max-width: 767px) {
  .art-search-bar__form {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
  }

  .art-search-bar__item,
  .art-search-bar__actions {
    width: 100%;
    min-width: 0;
  }

  .art-search-bar__actions :deep(.el-form-item__content) {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 8px;
  }

  .art-search-bar__actions :deep(.el-button) {
    min-height: 44px;
    margin: 0;
  }
}
</style>
