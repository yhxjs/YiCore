<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div class="node-palette" aria-label="节点库">
    <ElInput v-model="keyword" clearable placeholder="搜索节点" aria-label="搜索节点" />
    <p v-if="error" class="node-palette__status" role="status">{{ error }} <ElButton link @click="load">重新加载</ElButton></p>
    <p v-if="loading" class="node-palette__status">正在加载原子能力…</p>
    <div class="node-palette__groups">
      <section v-for="(group, index) in filtered" :key="group.title" class="node-palette__group">
        <hr v-if="index" class="node-palette__separator" /><h3>{{ group.title }}</h3>
        <button v-for="item in group.items" :key="item.id" type="button" class="node-palette__item" :data-node-type="item.kind" :aria-label="item.name" :data-palette-id="item.id" :disabled="disabled" :draggable="!disabled" @dragstart="drag($event, item)" @click="emit('add', item)">
          <span class="node-palette__glyph" aria-hidden="true" /><span class="node-palette__content"><span class="node-palette__name">{{ item.name }}</span><small class="node-palette__description">{{ item.description }}</small></span>
        </button>
        <p v-if="!group.items.length" class="node-palette__status">暂无可用能力</p>
      </section>
    </div>
  </div>
</template>
<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { fetchComponentList } from '@/api/engine/component'
import { fetchActionSubjects, type YcActionSubjectVO } from '@/api/engine/action'
import { fetchScriptList } from '@/api/engine/script'
import { useUserStore } from '@/store/modules/user'
import { nodeDragType, nodeLabels, type NodeTemplate } from './flow-model'
import { emptyObjectSchema, type FieldSchema } from '@/types/engine/field-schema'
import type { FlowNodeKind } from '@/types/engine/business-flow'
const props = defineProps<{ component?: boolean; inLoop?: boolean; disabled: boolean }>()
const emit = defineEmits<{ add: [template: NodeTemplate]; subjectsLoaded: [subjects: YcActionSubjectVO[]] }>()
type Item = NodeTemplate & { id: string; name: string; description: string }
const keyword = ref(''), error = ref(''), loading = ref(false), atomic = ref<Item[]>([]), gateways = ref<Item[]>([]), scripts = ref<Item[]>([])
const user = useUserStore()
const simple = (kind: FlowNodeKind, description: string): Item => ({ id: kind, kind, name: props.component && kind === 'MAP' ? '清洗与映射' : nodeLabels[kind], description })
const groups = computed(() => [
  { title: props.component ? '数据与字段' : '业务能力', items: [simple('DATA', '获取已授权的数据'), simple('COMPONENT', '调用已发布业务组件'), simple('MAP', '字段清洗与映射'), ...props.component ? [simple('COLLECTION', '筛选、清洗、去重')] : []] },
  ...props.component ? [{ title: '原子能力', items: atomic.value }, { title: '业务网关', items: gateways.value }, { title: '脚本', items: scripts.value }] : [],
  { title: '流程控制', items: [simple('IF', '满足 / 不满足'), simple('JUMP', '指定后续步骤'), ...props.component ? [simple('SWITCH', '按值选择分支'), simple('HALT', '显式终止执行')] : []] },
  ...props.component ? [{ title: '循环', items: [simple('FOR', '按次数执行循环体'), simple('WHILE', '按状态条件持续执行'), simple('ITERATOR', '逐条处理列表')] }] : [],
  ...props.inLoop ? [{ title: '循环控制', items: [simple('BREAK', '结束当前循环')] }] : []
])
const filtered = computed(() => {
  const term = keyword.value.trim().toLowerCase()
  return groups.value.flatMap(group => { const items = group.items.filter(item => `${item.name} ${item.description} ${item.capability ?? ''}`.toLowerCase().includes(term)); return items.length || !term ? [{ ...group, items }] : [] })
})
const output = (): FieldSchema => ({ type: 'object', properties: { result: emptyObjectSchema() }, required: ['result'] })
function configField(value: unknown): FieldSchema {
  const type = typeof value === 'string' ? value : typeof value === 'object' && value && 'type' in value ? String(value.type) : 'string'
  return type === 'object' || type === 'plain-json' ? emptyObjectSchema() : type === 'array' ? { type: 'array', items: { type: 'string' } } : type === 'number' || type === 'integer' || type === 'boolean' ? { type } : { type: 'string' }
}
async function load() {
  if (!props.component) return
  loading.value = true; error.value = ''
  const results = await Promise.allSettled([fetchComponentList(), fetchActionSubjects(), user.hasPermission('script:read') ? fetchScriptList({ current: 1, size: 100, enable: 1 }) : Promise.resolve({ list: [] })])
  const components = results[0]
  if (components.status === 'fulfilled') atomic.value = components.value.filter(c => c.nodeId && c.authoring && c.enable !== 0 && !['conditionJudge', 'actionTrigger'].includes(c.nodeId)).map(c => {
    const properties = Object.fromEntries(Object.entries((c.configSchema?.properties ?? {}) as Record<string, unknown>).filter(([key]) => !['voidReturn', 'targetVar', 'subjectCode', 'actionCode', 'params', 'failOnError'].includes(key)).map(([key, value]) => [key, configField(value)]))
    const config = c.nodeId === 'varAssign' ? { targetVar: 'result' } : {}
    return { id: `atomic:${c.nodeId}`, kind: 'ATOMIC', name: c.nodeName || c.nodeId!, description: c.nodeId!, capability: c.nodeId, config, inputSchema: { type: 'object', properties, required: (Array.isArray(c.configSchema?.required) ? c.configSchema.required as string[] : []).filter(k => Object.hasOwn(properties, k)) }, outputSchema: output() }
  })
  const registered = results[1]
  if (registered.status === 'fulfilled') {
    emit('subjectsLoaded', registered.value)
    gateways.value = registered.value.filter(subject => subject.code).map(subject => ({
      id: `gateway:${subject.code}`, kind: 'ATOMIC', name: subject.name || subject.code!, description: subject.desc || `${subject.actions?.length ?? 0} 个可选动作`,
      capability: 'actionTrigger', config: { subjectCode: subject.code, failOnError: true }, inputSchema: emptyObjectSchema(), outputSchema: output()
    }))
  }
  const published = results[2]
  if (published.status === 'fulfilled') scripts.value = published.value.list.filter(s => s.publishedVersionNo && s.scriptCode && s.language).map(s => ({ id: `script:${s.scriptCode}`, kind: 'SCRIPT', name: s.scriptName || s.scriptCode!, description: `${s.scriptCode} · v${s.publishedVersionNo}`, script: { code: s.scriptCode!, version: String(s.publishedVersionNo), language: s.language! }, inputSchema: emptyObjectSchema(), outputSchema: output() }))
  if (results.some(r => r.status === 'rejected')) error.value = '部分能力加载失败，请检查访问权限或重试。'
  loading.value = false
}
function drag(event: DragEvent, item: Item) { if (!event.dataTransfer || props.disabled) return; event.dataTransfer.effectAllowed = 'copy'; event.dataTransfer.setData(nodeDragType, JSON.stringify(item)) }
onMounted(load)
</script>
<style scoped>

  .node-palette {
    display: flex;
    min-height: 0;
    flex-direction: column;
  }

  .node-palette__groups {
    min-height: 0;
  }

  .node-palette__group h3 {
    margin: 10px 0 6px;
    font-size: 13px;
    font-weight: 600;
  }

  .node-palette__separator {
    margin: 10px 0 0;
    border: 0;
    border-top: 1px solid var(--yc-border, #d9dee8);
  }

  .node-palette__item {
    display: flex;
    width: 100%;
    min-height: 50px;
    align-items: center;
    gap: 10px;
    margin-bottom: 5px;
    padding: 7px 8px;
    border: 1px solid var(--yc-color-border);
    border-radius: var(--yc-radius-control);
    background: var(--yc-color-surface);
    color: var(--yc-color-text);
    cursor: grab;
    text-align: left;
    touch-action: pan-y;
    transition:
      border-color var(--yc-duration-fast) var(--yc-ease-out),
      background-color var(--yc-duration-fast) var(--yc-ease-out),
      transform var(--yc-duration-fast) var(--yc-ease-out);
    user-select: none;
  }

  .node-palette__item:hover,
  .node-palette__item:focus-visible {
    border-color: var(--yc-color-primary);
    background: color-mix(in srgb, var(--yc-color-primary-soft) 45%, var(--yc-color-surface));
    transform: translateY(-1px);
  }

  .node-palette__item:focus-visible {
    outline: 2px solid var(--yc-color-primary);
    outline-offset: 1px;
  }

  .node-palette__item:active {
    background: var(--yc-color-primary-soft);
    cursor: grabbing;
    transform: translateY(0);
  }

  .node-palette__item:disabled {
    cursor: not-allowed;
    opacity: 0.55;
    transform: none;
  }

  .node-palette__glyph {
    position: relative;
    width: 32px;
    height: 22px;
    flex: 0 0 auto;
    border: 1.5px solid var(--yc-color-primary);
    border-radius: var(--yc-radius-control);
    background: var(--yc-color-primary-soft);
  }

  .node-palette__glyph::before,
  .node-palette__glyph::after {
    position: absolute;
    top: 50%;
    width: 5px;
    height: 5px;
    border: 1px solid currentColor;
    border-radius: 50%;
    background: var(--yc-color-surface);
    content: '';
    transform: translateY(-50%);
  }

  .node-palette__glyph::before {
    left: -4px;
  }

  .node-palette__glyph::after {
    right: -4px;
  }

  .node-palette__item[data-node-type='SCRIPT'] .node-palette__glyph {
    border-color: var(--yc-color-warning);
    background: color-mix(in srgb, var(--yc-color-warning) 9%, var(--yc-color-surface));
    color: var(--yc-color-warning);
  }

  .node-palette__item[data-node-type='CHAIN_REF'] .node-palette__glyph {
    border-color: var(--yc-color-success);
    background: color-mix(in srgb, var(--yc-color-success) 9%, var(--yc-color-surface));
    color: var(--yc-color-success);
  }

  .node-palette__item:is([data-node-type='IF'], [data-node-type='SWITCH'])
  .node-palette__glyph {
    width: 20px;
    height: 20px;
    margin: 0 6px;
    border-color: var(--yc-color-warning);
    border-radius: 3px;
    background: color-mix(in srgb, var(--yc-color-warning) 9%, var(--yc-color-surface));
    color: var(--yc-color-warning);
    transform: rotate(45deg);
  }

  .node-palette__item:is([data-node-type='FOR'], [data-node-type='WHILE'], [data-node-type='ITERATOR'])
  .node-palette__glyph {
    border-color: var(--yc-color-danger);
    border-style: dashed;
    border-radius: var(--yc-radius-panel);
    background: color-mix(in srgb, var(--yc-color-danger) 7%, var(--yc-color-surface));
    color: var(--yc-color-danger);
  }

  .node-palette__item:is([data-node-type='HALT'], [data-node-type='BREAK'])
  .node-palette__glyph {
    width: 30px;
    height: 18px;
    margin: 0 1px;
    border-color: var(--yc-color-danger);
    border-radius: 999px;
    background: color-mix(in srgb, var(--yc-color-danger) 10%, var(--yc-color-surface));
    color: var(--yc-color-danger);
  }

  .node-palette__item:is([data-node-type='HALT'], [data-node-type='BREAK'])
  .node-palette__glyph::after {
    display: none;
  }

  .node-palette__content {
    display: flex;
    min-width: 0;
    flex: 1;
    flex-direction: column;
    gap: 2px;
  }

  .node-palette__name,
  .node-palette__description {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .node-palette__name {
    color: var(--yc-color-text);
    font-size: 13px;
    font-weight: 600;
    line-height: 1.3;
  }

  .node-palette__description,
  .node-palette__status {
    color: var(--yc-color-text-secondary);
    font-size: 12px;
  }

  @media (prefers-reduced-motion: reduce) {
    .node-palette__item {
      transition: none;
    }
  }

</style>
