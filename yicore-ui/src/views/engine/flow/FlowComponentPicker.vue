<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <ElDialog :model-value="modelValue" title="选择业务组件" width="min(720px, calc(100vw - 32px))" :close-on-click-modal="false" @update:model-value="emit('update:modelValue', $event)">
    <p class="help">选择已发布的组件作为一个步骤使用，选定后配置它的输入和输出。</p>
    <ElInput v-model="keyword" aria-label="搜索业务组件" placeholder="搜索组件名称或编码" :disabled="busy" clearable autofocus />
    <div class="catalog" v-loading="loading" aria-label="可用业务组件" :aria-busy="loading">
      <ElAlert v-if="loadError" :title="loadError" type="error" :closable="false" show-icon />
      <ElButton v-if="loadError" @click="search">重新加载</ElButton>
      <p v-else-if="!loading && !components.length" class="empty" role="status">{{ keyword.trim() ? '没有找到可使用的组件，请尝试其他关键词。' : '暂无可使用的组件，请联系开发人员发布并授权。' }}</p>
      <div v-else class="component-options">
        <button v-for="component in components" :key="`${component.code}:${component.version}`" type="button" class="component-option" :class="{ selected: selected === component }" :aria-pressed="selected === component" :disabled="loading || busy" @click="selected = component">
          <span class="option-title"><strong>{{ component.name }}</strong><span>v{{ component.version }}</span></span>
          <span class="option-description">{{ component.description || '暂无说明' }}</span>
          <span class="option-meta">{{ component.category || '未分类' }} · {{ component.code }}</span>
          <span class="option-meta">输入 {{ Object.keys(component.inputSchema.properties ?? {}).length }} 项 · 输出 {{ Object.keys(component.outputSchema.properties ?? {}).length }} 项</span>
        </button>
      </div>
    </div>
    <ElPagination v-if="total > size" :current-page="current" :page-size="size" :total="total" :disabled="loading || busy" layout="prev, pager, next" :pager-count="5" @current-change="current = $event; search()" />
    <ElAlert v-if="error" :title="error" type="error" :closable="false" show-icon />
    <template #footer><div class="picker-footer"><span role="status">{{ selected ? `已选择：${selected.name} · v${selected.version}` : '请选择一个组件' }}</span><div><ElButton @click="emit('update:modelValue', false)">取消</ElButton><ElButton type="primary" :disabled="!selected || loading || busy" :loading="busy" @click="selected && emit('choose', selected)">使用此组件</ElButton></div></div></template>
  </ElDialog>
</template>
<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { fetchBusinessComponents, type BusinessComponent } from '@/api/engine/business-component'
import { useUserStore } from '@/store/modules/user'
const props = defineProps<{ modelValue: boolean; busy: boolean; error: string }>()
const emit = defineEmits<{ 'update:modelValue': [value: boolean]; choose: [component: BusinessComponent] }>()
const user = useUserStore(), keyword = ref(''), components = ref<BusinessComponent[]>([]), selected = ref<BusinessComponent>()
const current = ref(1), total = ref(0), size = ref(30), loading = ref(false), loadError = ref('')
let sequence = 0, timer: ReturnType<typeof setTimeout> | undefined
async function search() {
  clearTimeout(timer)
  if (!props.modelValue) return
  const request = ++sequence; loading.value = true; loadError.value = ''; selected.value = undefined; components.value = []
  try {
    const page = await fetchBusinessComponents({ keyword: keyword.value.trim(), current: current.value })
    if (request !== sequence || !props.modelValue) return
    components.value = page.list.filter(c => user.session?.superAdmin || c.permissions.includes('component:use'))
    total.value = page.total; size.value = page.size
  } catch { if (request === sequence) loadError.value = '组件目录加载失败，请重试。' }
  finally { if (request === sequence) loading.value = false }
}
watch(keyword, () => {
  clearTimeout(timer); ++sequence; selected.value = undefined; components.value = []; total.value = 0
  if (!props.modelValue) return
  loading.value = true; current.value = 1; timer = setTimeout(search, 250)
})
watch(() => props.modelValue, open => {
  clearTimeout(timer); ++sequence; selected.value = undefined; loadError.value = ''; total.value = 0
  if (open) { keyword.value = ''; current.value = 1; void search() }
  else { components.value = []; loading.value = false }
})
onBeforeUnmount(() => { ++sequence; clearTimeout(timer) })
</script>
<style scoped>
.help, .option-description, .option-meta { color: var(--yc-color-text-secondary); font-size: 13px; line-height: 1.6; }
.help { margin: 0 0 16px; }
.catalog { min-height: 170px; max-height: min(440px, 50vh); overflow: auto; margin: 16px 0; padding: 2px; }
.component-options { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.component-option { text-align: left; padding: 14px; border: 1px solid var(--yc-color-border); border-radius: var(--yc-radius-control); background: var(--yc-color-surface); color: var(--yc-color-text); font: inherit; cursor: pointer; min-width: 0; overflow-wrap: anywhere; }
.component-option > span { display: block; }
.component-option .option-title { display: flex; justify-content: space-between; gap: 12px; margin-bottom: 8px; }
.component-option.selected { border-color: var(--el-color-primary); background: var(--el-color-primary-light-9); }
.component-option:hover, .component-option:focus-visible { outline: 2px solid var(--el-color-primary); outline-offset: 1px; }
.component-option:disabled { cursor: wait; opacity: .6; }
.option-description { margin-bottom: 8px; }
.empty { padding: 36px 12px; text-align: center; color: var(--yc-color-text-secondary); }
.picker-footer { display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 12px; text-align: left; }
.picker-footer > span { color: var(--yc-color-text-secondary); font-size: 13px; overflow-wrap: anywhere; }
@media (max-width: 540px) { .component-options { grid-template-columns: minmax(0, 1fr); } .picker-footer > div { margin-left: auto; } }
</style>
