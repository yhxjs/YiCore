<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <ArtSearchBar
    v-model="formData"
    :items="searchItems"
    @search="handleSearch"
    @reset="handleReset"
  />
</template>

<script setup lang="ts">
  import type { SearchFormItem, SearchModel } from '@/types/common/ui'

  defineOptions({ name: 'TraceSearch' })

  interface Props {
    modelValue: SearchModel
  }

  interface Emits {
    (e: 'update:modelValue', value: SearchModel): void
    (e: 'search', params: SearchModel): void
    (e: 'reset'): void
  }

  const props = defineProps<Props>()
  const emit = defineEmits<Emits>()

  const formData = computed({
    get: () => props.modelValue,
    set: (val) => emit('update:modelValue', val)
  })

  const searchItems = computed<SearchFormItem[]>(() => [
    {
      label: 'traceId',
      key: 'traceId',
      type: 'input',
      props: { placeholder: '请输入 traceId', clearable: true }
    },
    {
      label: '链名称',
      key: 'chainName',
      type: 'input',
      props: { placeholder: '请输入链名称', clearable: true }
    },
    {
      label: '操作人',
      key: 'operatorName',
      type: 'input',
      props: { placeholder: '请输入操作人', clearable: true }
    },
    {
      label: '开始时间',
      key: 'startTimeFrom',
      type: 'datetime',
      props: {
        placeholder: '起始时间',
        clearable: true,
        valueFormat: 'YYYY-MM-DD HH:mm:ss'
      }
    },
    {
      label: '结束时间',
      key: 'startTimeTo',
      type: 'datetime',
      props: {
        placeholder: '截止时间',
        clearable: true,
        valueFormat: 'YYYY-MM-DD HH:mm:ss'
      }
    }
  ])

  const handleSearch = () => {
    emit('search', formData.value)
  }

  const handleReset = () => {
    emit('reset')
  }
</script>
