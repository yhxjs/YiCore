<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <section class="trace-visual" data-testid="trace-visualization" :aria-busy="loading">
    <div v-if="loading" class="visual-state" role="status">
      <ElSkeleton animated :rows="4" />
      <span>正在加载执行轨迹 · {{ loadedCount }} / {{ detail.stepTotal }} 条事件</span>
    </div>
    <div v-else-if="error" class="visual-state" role="alert">
      <strong>可视化轨迹加载失败</strong><span>{{ error }}</span>
      <ElButton @click="load">重新加载</ElButton>
    </div>
    <div v-else-if="!scope" class="visual-state">
      <strong>此执行版本没有可视化画布</strong>
      <span>可切换到“事件”查看执行记录。</span>
    </div>
    <template v-else>
      <div class="visual-toolbar">
        <nav aria-label="执行轨迹层级" class="visual-breadcrumb">
          <template v-for="(level, index) in levels" :key="level.scope.key">
            <span v-if="index" aria-hidden="true">›</span>
            <button type="button" :aria-current="index === levels.length - 1 ? 'location' : undefined" @click="goTo(index)">
              {{ level.scope.name }}<small>{{ level.scope.nodeId || `v${level.scope.graph.chainVersion}` }}</small>
            </button>
          </template>
        </nav>
        <ElSelect v-if="siblings.length" :model-value="scope.key" aria-label="选择执行轮次或调用" placeholder="选择执行轮次或调用" class="iteration-select" @update:model-value="changeVariant">
          <ElOption v-for="sibling in siblings" :key="sibling.key" :label="sibling.variant" :value="sibling.key" />
        </ElSelect>
      </div>
      <p v-if="trace?.detail.traceStatus !== 'COMPLETE'" class="visual-notice" role="status">
        {{ trace?.detail.traceStatus === 'RUNNING' ? '执行仍在进行，刷新详情可查看最新进展。' : '轨迹不完整；缺少记录的节点不判定为未执行。' }}
      </p>
      <div class="visual-legend" aria-label="执行状态图例">
        <span v-for="(label, state) in stateLabels" :key="state"><i :class="`tone-${tones[state]}`" />{{ label }}</span>
        <span class="path-legend">实线：已执行路径 · 虚线：无路径记录</span>
      </div>
      <section v-if="selectedNode && selectedExecution" class="visual-node-detail" data-testid="trace-visual-node-detail">
        <div class="node-heading">
          <div><strong>{{ selectedNode.name }}</strong><small>{{ selectedNode.id }}</small></div>
          <ElTag :type="tones[selectedExecution.state]">{{ stateLabels[selectedExecution.state] }}</ElTag>
          <span v-if="selectedExecution.durationMs != null">{{ selectedExecution.durationMs }} ms</span>
          <ElButton v-if="children.length" type="primary" plain @click="enterNode(selectedNode.id)">{{ selectedNode.body ? '查看循环体' : '查看组件' }}</ElButton>
        </div>
        <p v-if="(selectedNode.body || selectedNode.callNodeId) && !children.length" class="visual-notice">当前层没有可查看的内部执行记录。</p>
        <div class="node-data">
          <section v-for="item in selectedData" :key="item.key" :data-testid="`trace-node-${item.key}`" :aria-label="`节点${item.label}`">
            <header><strong>{{ item.label }}</strong><span v-if="item.data.state === 'captured' && (item.data.attempt ?? 0) > 1">第 {{ item.data.attempt }} 次尝试</span>
              <ElButton v-if="item.data.state === 'captured'" size="small" text :aria-label="`复制节点${item.label}`" @click="copyValue(item.data.value)">复制</ElButton>
            </header>
            <pre v-if="item.data.state === 'captured'">{{ JSON.stringify(item.data.value, null, 2) }}</pre>
            <p v-else>{{ item.data.message }}</p>
          </section>
        </div>
        <p v-if="selectedNode.kind === 'MAP'" class="data-note">输入展示字段绑定与取值后的值。</p>
        <details v-if="selectedExecution.events.length" class="node-events">
          <summary>查看节点事件（{{ selectedExecution.events.length }} 条）</summary>
          <ol>
            <li v-for="event in selectedExecution.events" :key="event.stepOrder">
              <strong>#{{ event.stepOrder }} · {{ event.eventType }}</strong>
              <span v-if="event.durationMs != null"> · {{ event.durationMs }} ms</span>
              <p v-if="event.errorMsg">{{ event.errorMsg }}</p>
              <pre>{{ formatJson(event.detailJson) }}</pre>
            </li>
          </ol>
        </details>
      </section>
      <p v-else class="visual-hint">点击节点查看执行详情；双击组件或循环节点查看内部轨迹。</p>
      <div class="visual-canvas">
        <FlowCanvas :model-value="document!" :component="scope.calls.length > 0" :scope-key="scope.key"
          readonly :errors="[]" :selected="selected" :execution="execution"
          @select-node="selected = $event" @clear-selection="selected = undefined" @enter-loop="enterNode" />
      </div>
    </template>
  </section>
</template>
<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { ElButton, ElMessage, ElOption, ElSelect, ElSkeleton, ElTag } from 'element-plus'
import type { YcTraceDetailVO } from '@/api/engine/trace'
import FlowCanvas from '../../flow/FlowCanvas.vue'
import { canvasDocument, childScopes, executedEdges, loadVisualTrace, nodeExecution, nodeValue, rootScope, scopeEvents, stateLabels, visualEvents, type NodeState, type TraceScope, type VisualTrace } from './trace-visual'

const props = defineProps<{ detail: YcTraceDetailVO }>()
const trace = shallowRef<VisualTrace>()
const loading = ref(false), error = ref(''), loadedCount = ref(0)
const levels = shallowRef<{ scope: TraceScope; siblings: TraceScope[] }[]>([])
const selected = ref<string>()
let controller: AbortController | undefined
const tones: Record<NodeState, 'success' | 'danger' | 'primary' | 'info'> = { SUCCEEDED: 'success', FAILED: 'danger', RUNNING: 'primary', SKIPPED: 'info', UNKNOWN: 'info' }
const scope = computed(() => levels.value.at(-1)?.scope)
const siblings = computed(() => levels.value.at(-1)?.siblings ?? [])
const events = computed(() => visualEvents(trace.value?.steps ?? []))
const currentEvents = computed(() => scope.value ? scopeEvents(scope.value, events.value) : [])
const document = computed(() => scope.value && canvasDocument(scope.value.document))
const executions = computed(() => Object.fromEntries((scope.value?.document.nodes ?? []).map(node => [node.id, nodeExecution(node, currentEvents.value, trace.value!.detail.traceStatus)])))
const execution = computed(() => ({ nodes: Object.fromEntries(Object.entries(executions.value).map(([id, value]) => [id, {
  label: `${stateLabels[value.state]}${value.durationMs != null ? ` · ${value.durationMs} ms` : ''}`, tone: tones[value.state]
}])), edges: scope.value ? executedEdges(scope.value.document, currentEvents.value) : [] }))
const selectedNode = computed(() => scope.value?.document.nodes.find(node => node.id === selected.value))
const selectedExecution = computed(() => selected.value ? executions.value[selected.value] : undefined)
const children = computed(() => scope.value && selectedNode.value ? childScopes(scope.value, selectedNode.value, events.value, trace.value?.graphs ?? []) : [])
const selectedData = computed(() => selectedNode.value && scope.value && trace.value
  ? (['input', 'output'] as const).map(key => ({ key, label: key === 'input' ? '输入' : '输出', data: nodeValue(selectedNode.value!, key, currentEvents.value, scope.value!, trace.value!) })) : [])

async function copyValue(value: unknown) {
  try { await navigator.clipboard.writeText(JSON.stringify(value, null, 2)); ElMessage.success('已复制') }
  catch { ElMessage.error('复制失败，请手动选择 JSON 复制') }
}

async function load() {
  controller?.abort()
  const owner = new AbortController(); controller = owner
  loading.value = true; error.value = ''; trace.value = undefined; levels.value = []; selected.value = undefined
  loadedCount.value = props.detail.steps.length
  try {
    const result = await loadVisualTrace(props.detail, owner.signal, count => { if (controller === owner) loadedCount.value = count })
    if (owner.signal.aborted || controller !== owner) return
    trace.value = result
    const root = rootScope(result)
    levels.value = root ? [{ scope: root, siblings: [] }] : []
  } catch (failure) {
    if (!owner.signal.aborted && controller === owner) error.value = failure instanceof Error ? failure.message : '请检查网络后重试'
  } finally {
    if (controller === owner) loading.value = false
  }
}
function enterNode(id: string) {
  const node = scope.value?.document.nodes.find(item => item.id === id)
  if (!scope.value || !node) return
  const variants = childScopes(scope.value, node, events.value, trace.value?.graphs ?? [])
  if (!variants[0]) return
  levels.value = [...levels.value, { scope: variants[0], siblings: variants }]; selected.value = undefined
}
function goTo(index: number) { levels.value = levels.value.slice(0, index + 1); selected.value = undefined }
function changeVariant(key: string) {
  const variant = siblings.value.find(item => item.key === key)
  if (variant) { levels.value = [...levels.value.slice(0, -1), { scope: variant, siblings: siblings.value }]; selected.value = undefined }
}
function formatJson(value: string) { try { return JSON.stringify(JSON.parse(value), null, 2) } catch { return value } }
watch(() => props.detail, load, { immediate: true })
onBeforeUnmount(() => controller?.abort())
</script>
<style scoped>
.trace-visual { min-width: 0; }
.visual-state { display: grid; justify-items: start; gap: 16px; padding: 24px 16px; color: var(--yc-color-text-secondary); }
.visual-state .el-skeleton { min-width: 240px; }
.visual-toolbar { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; padding: 12px; border-bottom: 1px solid var(--yc-color-border); }
.visual-breadcrumb { display: flex; flex: 1; flex-wrap: wrap; align-items: center; gap: 8px; min-width: 0; }
.visual-breadcrumb button { text-align: left; color: var(--yc-color-primary); background: none; border: 0; padding: 4px; font: inherit; font-size: 13px; cursor: pointer; overflow-wrap: anywhere; }
.visual-breadcrumb button[aria-current] { color: var(--yc-color-text); font-weight: 600; }
.visual-breadcrumb small, .node-heading small { display: block; margin-top: 4px; color: var(--yc-color-text-muted); font-size: 11px; font-weight: 400; }
.iteration-select { width: 190px; }
.visual-legend { display: flex; flex-wrap: wrap; align-items: center; gap: 8px 12px; padding: 10px 12px; font-size: 12px; color: var(--yc-color-text-secondary); }
.visual-legend span { display: inline-flex; align-items: center; gap: 5px; }
.visual-legend i { width: 7px; height: 7px; border-radius: 50%; }
.tone-success { background: var(--el-color-success); }
.tone-danger { background: var(--el-color-danger); }
.tone-primary { background: var(--el-color-primary); }
.tone-info { background: var(--el-color-info); }
.path-legend { flex-basis: 100%; }
.visual-canvas { height: clamp(440px, 58vh, 760px); border-bottom: 1px solid var(--yc-color-border); }
.visual-node-detail { padding: 12px; border-top: 1px solid var(--yc-color-border); }
.node-heading { display: flex; flex-wrap: wrap; align-items: center; gap: 12px; font-size: 13px; }
.node-heading > div { flex: 1; min-width: 120px; overflow-wrap: anywhere; }
.node-data { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; margin-top: 12px; }
.node-data section { min-width: 0; border: 1px solid var(--yc-color-border); border-radius: var(--yc-radius-control); overflow: hidden; }
.node-data header { display: flex; align-items: center; gap: 8px; padding: 4px 10px; min-height: 32px; font-size: 12px; border-bottom: 1px solid var(--yc-color-border); }
.node-data header .el-button { margin-left: auto; }
.node-data pre { margin: 0; padding: 10px; max-height: 180px; overflow: auto; white-space: pre-wrap; overflow-wrap: anywhere; font-size: 12px; background: var(--yc-color-surface-muted); }
.node-data p { margin: 0; padding: 12px 10px; font-size: 12px; line-height: 1.6; color: var(--yc-color-text-secondary); }
.data-note { margin: 8px 0 0; color: var(--yc-color-text-secondary); font-size: 12px; }
.node-events { margin-top: 16px; font-size: 12px; }
.node-events summary { cursor: pointer; padding: 6px 0; }
.node-events ol { padding-left: 20px; max-height: 260px; overflow: auto; }
.node-events li { margin-bottom: 12px; overflow-wrap: anywhere; }
.node-events pre { white-space: pre-wrap; overflow-wrap: anywhere; max-height: 240px; overflow: auto; padding: 10px; background: var(--yc-color-surface-muted); }
.visual-hint, .visual-notice { margin: 0; padding: 12px; color: var(--yc-color-text-secondary); font-size: 12px; line-height: 1.6; }
button:focus-visible, summary:focus-visible { outline: 2px solid var(--el-color-primary); outline-offset: 2px; }
@media (max-width: 767px) { .visual-breadcrumb button { min-height: 44px; } .visual-toolbar { gap: 6px; } .visual-canvas { height: 480px; } .node-data { grid-template-columns: minmax(0, 1fr); } }
</style>
