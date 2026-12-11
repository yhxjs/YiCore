<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div ref="shell" class="canvas-shell" tabindex="0" :aria-label="readonly ? '只读执行画布，可搜索、缩放和选择节点' : `${component ? '组件规则' : '业务流程'}画布，可拖动节点，方向键移动，Delete 或 Backspace 删除选中节点或连线`" @keydown.capture="handleKeydown" @dragover="dragOver" @drop="dropNode">
    <div ref="container" class="canvas" />
    <div ref="overlays" class="canvas-overlays">
      <form class="canvas-search" role="search" aria-label="画布搜索" @submit.prevent="focusFirstResult">
        <ElInput v-model="query" clearable aria-label="搜索当前画布" placeholder="搜索名称、ID、动作" @focus="searchOpen = true" @input="searchOpen = true" @keydown.esc.stop="searchOpen = false" />
        <div v-if="query.trim() && searchOpen" class="canvas-search-results">
          <p role="status">{{ results.length ? `当前层找到 ${results.length} 个节点` : '当前层无匹配节点' }}</p>
          <button v-for="node in results" :key="node.id" type="button" @click="focusNode(node.id)"><span>{{ presentation(node).title }}</span><small v-if="presentation(node).subtitle">{{ presentation(node).subtitle }}</small></button>
        </div>
      </form>
      <FlowMinimap v-if="minimapVisible" :nodes="minimap.nodes" :edges="minimap.edges" :viewport="minimap.viewport" @navigate="panTo" @fit="fit" />
    </div>
    <div class="canvas-tools"><ElButton size="small" @click="fit">适应画布</ElButton><ElButton size="small" @click="flow?.zoom(true)">放大</ElButton><ElButton size="small" @click="flow?.zoom(false)">缩小</ElButton><ElButton size="small" :aria-expanded="minimapVisible" @click="toggleMinimap">小地图</ElButton></div>
  </div>
</template>
<script setup lang="ts">
import { computed, nextTick, onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import LogicFlow, { RectNode, RectNodeModel, PolylineEdge, PolylineEdgeModel, getTextWidth, h } from '@logicflow/core'
import '@logicflow/core/lib/style/index.css'
import type { YcActionSubjectVO } from '@/api/engine/action'
import type { BusinessFlowDocument, BusinessFlowNode } from '@/types/engine/business-flow'
import { clone, setTarget, stepKinds, controlKinds, loopKinds, nodePorts, nodeDragType, type NodeTemplate, type NodePosition } from './flow-model'
import { nodePresentation, matchesNode } from './flow-presentation'
import FlowMinimap from './FlowMinimap.vue'
const props = withDefaults(defineProps<{ modelValue: BusinessFlowDocument; component?: boolean; scopeKey?: string; readonly: boolean; selected?: string; selectedEdge?: string; errors: string[]; marked?: string[]; actionSubjects?: YcActionSubjectVO[]; execution?: { nodes: Record<string, { label: string; tone: 'success' | 'danger' | 'primary' | 'info' }>; edges: string[] } }>(), { marked: () => [], actionSubjects: () => [] })
const emit = defineEmits<{ 'update:modelValue': [value: BusinessFlowDocument]; selectNode: [id: string]; selectEdge: [id: string]; clearSelection: []; deleteSelection: []; addNode: [template: NodeTemplate, position: NodePosition]; enterLoop: [id: string] }>()
const container = ref<HTMLElement>(), shell = ref<HTMLElement>(), overlays = ref<HTMLElement>()
const query = ref(''), searchOpen = ref(false), minimapVisible = ref(false)
const presentation = (node: BusinessFlowNode) => nodePresentation(node, !!props.component, props.actionSubjects)
const results = computed(() => props.modelValue.nodes.filter(node => matchesNode(node, query.value, !!props.component, props.actionSubjects)))
const minimap = ref<InstanceType<typeof FlowMinimap>['$props']>({ nodes: [], edges: [], viewport: { x: 0, y: 0, width: 1, height: 1 } })
let minimapFrame = 0, minimapToggled = false
let flow: LogicFlow | undefined, rendering = false, resize: ResizeObserver | undefined, theme: MutationObserver | undefined
class BusinessNodeModel extends RectNodeModel {
  // Keep ports mounted while the pointer leaves the node during a connection drag.
  setIsShowAnchor() { this.isShowAnchor = true }
  setAttributes() {
    const boundary = this.properties.kind === 'START' || this.properties.kind === 'END'
    this.width = Math.max(boundary ? 88 : 196, ...this.text.value.split('\n').map(line => Math.ceil(getTextWidth(line, '13px sans-serif')) + 24))
    this.height = this.properties.execution ? Math.max(72, this.text.value.split('\n').length * 18 + 20) : boundary ? 40 : 72; this.radius = 6; this.isShowAnchor = true
  }
  getDefaultAnchor() {
    const ports = Array.isArray(this.properties.ports) ? this.properties.ports as string[] : ['NEXT']
    return [
      ...(this.properties.kind === 'START' ? [] : [{ id: `${this.id}::IN`, x: this.x, y: this.y - this.height / 2, edgeAddable: false }]),
      ...(this.properties.kind === 'END' ? [] : ports.map((port, index) => ({ id: `${this.id}::${port}`, x: this.x + (index - (ports.length - 1) / 2) * Math.min(90, 160 / Math.max(1, ports.length - 1)), y: this.y + this.height / 2 })))
    ]
  }
  getOuterGAttributes() { return { ...super.getOuterGAttributes(), role: 'button', tabindex: '0', 'aria-label': '画布节点：' + String(this.properties.label), 'aria-pressed': String(this.properties.active === true), 'data-node-id': this.id, 'data-execution-state': this.properties.execution ? String(this.properties.execution) : undefined } }
  getNodeStyle() { return { ...super.getNodeStyle(), fill: String(this.properties.fill), stroke: String(this.properties.stroke), strokeWidth: this.properties.active ? 2 : 1, strokeDasharray: this.properties.loop ? '5 3' : 'none' } }
  getTextStyle() { return { ...super.getTextStyle(), color: String(this.properties.ink), fontSize: 13 } }
}
class BusinessNodeView extends RectNode {
  getShape() {
    const { model } = this.props
    const shape = super.getShape()
    const ports = model.anchors.filter(a => a.id !== `${model.id}::IN` && a.id !== `${model.id}::NEXT`)
    return h('g', {}, [shape, ...ports.map(port => h('text', { x: port.x, y: port.y - 8, 'text-anchor': 'middle', fill: String(model.properties.ink), 'font-size': 10, 'pointer-events': 'none' }, port.id?.split('::')[1]))])
  }
}
class TraceEdgeModel extends PolylineEdgeModel {
  getEdgeStyle() { return { ...super.getEdgeStyle(), stroke: String(this.properties.stroke), strokeWidth: this.properties.executed ? 2.5 : 1, strokeDasharray: this.properties.executed ? 'none' : '5 4' } }
  getArrowStyle() { return { ...super.getArrowStyle(), stroke: String(this.properties.stroke), fill: String(this.properties.stroke) } }
}
function nodeText(node: BusinessFlowNode) {
  const { title, subtitle } = presentation(node)
  const execution = props.execution?.nodes[node.id]
  if (execution) return `${node.name}\n${node.id}\n${execution.label}`
  return `${title}${subtitle ? `\n${subtitle}` : ''}`
}
function render() {
  if (!flow || !container.value) return
  const focusedNode = container.value.contains(document.activeElement) ? document.activeElement?.closest('[data-node-id]')?.getAttribute('data-node-id') : null
  rendering = true
  const colors = getComputedStyle(container.value)
  const color = (name: string, fallback: string) => colors.getPropertyValue(name).trim() || fallback
  flow.updateEditConfig({ isSilentMode: props.readonly, snapGrid: false, stopScrollGraph: false, stopZoomGraph: false })
  flow.setTheme({ polyline: { stroke: color('--yc-color-text-secondary', '#606266') }, edgeText: { textWidth: 90, fontSize: 12, color: color('--yc-color-text', '#303133'), background: { fill: color('--yc-color-surface', '#fff') } } })
  flow.render({
    nodes: props.modelValue.nodes.map(node => ({ id: node.id, type: 'business-node', x: node.x, y: node.y, text: nodeText(node), properties: {
      kind: node.kind, ports: nodePorts(node), label: node.name, loop: loopKinds.includes(node.kind), active: node.id === props.selected, fill: props.marked.includes(node.id) ? color('--el-color-primary-light-9', '#ecf5ff') : color('--yc-color-surface', '#fff'), ink: color('--yc-color-text', '#303133'),
      stroke: props.errors.includes(node.id) ? color('--el-color-danger', '#f56c6c') : node.id === props.selected ? color('--el-color-primary', '#409eff') : loopKinds.includes(node.kind) ? color('--yc-color-danger', '#f56c6c') : ['IF', 'SWITCH'].includes(node.kind) ? color('--yc-color-warning', '#e6a23c') : color('--yc-color-primary', '#409eff'),
      ...(props.execution?.nodes[node.id] ? {
        execution: props.execution.nodes[node.id]!.label,
        label: `${node.name}，${props.execution.nodes[node.id]!.label}`,
        fill: color(`--el-color-${props.execution.nodes[node.id]!.tone}-light-9`, '#f4f4f5'),
        stroke: node.id === props.selected ? color('--el-color-primary', '#409eff') : color(`--el-color-${props.execution.nodes[node.id]!.tone}`, '#909399')
      } : {})
    } })),
    edges: props.modelValue.edges.map(e => ({ id: e.id, type: props.execution ? 'trace-edge' : 'polyline', sourceNodeId: e.source, targetNodeId: e.target,
      sourceAnchorId: `${e.source}::${e.port ?? 'NEXT'}`, targetAnchorId: `${e.target}::IN`, properties: { port: e.port, executed: props.execution?.edges.includes(e.id), stroke: props.execution?.edges.includes(e.id) ? color('--el-color-success', '#67c23a') : color('--el-color-info-light-5', '#c8c9cc') },
      text: e.port === 'TRUE' ? '满足' : e.port === 'FALSE' ? '不满足' : props.modelValue.nodes.find(n => n.id === e.source)?.kind === 'JUMP' ? '跳转' : '' }))
  })
  if (props.selectedEdge) flow.selectEdgeById(props.selectedEdge)
  rendering = false
  if (focusedNode) void nextTick(() => Array.from(container.value?.querySelectorAll<SVGElement>('[data-node-id]') ?? []).find(node => node.getAttribute('data-node-id') === focusedNode)?.focus({ preventScroll: true }))
  updateMinimap()
}
function updateMinimap() {
  cancelAnimationFrame(minimapFrame)
  minimapFrame = requestAnimationFrame(() => {
    if (!flow) return
    const graph = flow.graphModel, transform = flow.getTransform()
    minimap.value = {
      nodes: graph.nodes.map(node => ({ id: node.id, x: node.x, y: node.y, width: node.width, height: node.height, selected: node.id === props.selected, stroke: String(node.properties.stroke) })),
      edges: graph.edges.map(edge => ({ id: edge.id, points: edge.pointsList.map(p => `${p.x},${p.y}`).join(' ') })),
      viewport: { x: -transform.TRANSLATE_X / transform.SCALE_X, y: -transform.TRANSLATE_Y / transform.SCALE_Y, width: graph.width / transform.SCALE_X, height: graph.height / transform.SCALE_Y }
    }
  })
}
function panTo(point: NodePosition) { flow?.focusOn(point) }
function toggleMinimap() { minimapToggled = true; minimapVisible.value = !minimapVisible.value }
function resizeCanvas() {
  flow?.resize()
  if (!minimapToggled) minimapVisible.value = (container.value?.clientWidth ?? 0) >= 440
  updateMinimap()
}
async function focusNode(id: string) {
  if (!props.modelValue.nodes.some(node => node.id === id)) return
  searchOpen.value = false; emit('selectNode', id)
  await nextTick()
  const node = flow?.getNodeModelById(id)
  if (!flow || !node) return
  flow.resize(); flow.zoom(Math.min(1, Math.max(0.2, (flow.graphModel.width - 40) / node.width)))
  flow.focusOn(id); focusCanvas()
}
function focusFirstResult() { if (results.value[0]) void focusNode(results.value[0].id) }
function focusInput() {
  const input = props.modelValue.nodes.find(node => node.kind === 'START')
  const node = input && flow?.getNodeModelById(input.id)
  if (!flow || !node) return
  flow.resize()
  const scale = Math.min(1, Math.max(0.2, (flow.graphModel.width - 40) / node.width))
  flow.zoom(scale)
  const top = (overlays.value?.offsetHeight ?? 0) + 44 + node.height * scale / 2
  flow.focusOn({ x: node.x, y: node.y + (flow.graphModel.height / 2 - top) / scale })
}
function dragOver(event: DragEvent) {
  if (props.readonly || !event.dataTransfer?.types.includes(nodeDragType)) return
  event.preventDefault(); event.dataTransfer.dropEffect = 'copy'
}
function dropNode(event: DragEvent) {
  if (props.readonly || !flow || !event.dataTransfer?.types.includes(nodeDragType)) return
  event.preventDefault()
  try {
    const template = JSON.parse(event.dataTransfer.getData(nodeDragType)) as NodeTemplate
    if (![...stepKinds, ...controlKinds, ...props.component ? ['COLLECTION', 'ATOMIC', 'SCRIPT', 'SWITCH', 'HALT', 'BREAK', ...loopKinds] : []].includes(template.kind)) return
    emit('addNode', template, flow.getPointByClient(event.clientX, event.clientY).canvasOverlayPosition)
  } catch { ElMessage.warning('节点数据无效，请重新拖入。') }

}
function fit() {
  if (!flow || !container.value) return
  flow.fitView(40, 40)
  if (flow.graphModel.transformModel.SCALE_X > 1) flow.zoom(1, [container.value.clientWidth / 2, container.value.clientHeight / 2])
  flow.translateCenter()
}
function change(mutator: (doc: BusinessFlowDocument) => void) {
  if (rendering || props.readonly) return
  const doc = clone(props.modelValue); mutator(doc); emit('update:modelValue', doc)
}
function handleKeydown(event: KeyboardEvent) {
  if (event.isComposing || event.ctrlKey || event.metaKey || event.altKey || (event.target instanceof Element && event.target.closest('input, textarea, select, [contenteditable="true"], .canvas-tools, .canvas-search, .canvas-minimap'))) return
  const focusedNode = event.target instanceof Element ? event.target.closest('[data-node-id]')?.getAttribute('data-node-id') : null
  if (focusedNode && (event.key === 'Enter' || event.key === ' ')) {
    event.preventDefault(); event.stopPropagation()
    if (!event.repeat) emit('selectNode', focusedNode)
    return
  }
  if (props.readonly || (focusedNode && focusedNode !== props.selected)) return
  if (event.key === 'Delete' || event.key === 'Backspace') { event.preventDefault(); event.stopPropagation(); if (!event.repeat) emit('deleteSelection'); return }
  if (!props.selected || props.selectedEdge) return
  const delta: Record<string, [number, number]> = { ArrowLeft: [-16, 0], ArrowRight: [16, 0], ArrowUp: [0, -16], ArrowDown: [0, 16] }
  const move = delta[event.key]; if (!move) return
  event.preventDefault(); change(doc => { const node = doc.nodes.find(n => n.id === props.selected); if (node) { node.x += move[0]; node.y += move[1] } })
}
function focusCanvas() { void nextTick(() => shell.value?.focus({ preventScroll: true })) }
watch(() => [props.modelValue, props.selected, props.selectedEdge, props.errors, props.readonly, props.marked, props.actionSubjects, props.execution], render, { deep: true })
watch(() => props.scopeKey, async () => { query.value = ''; searchOpen.value = false; await nextTick(); focusInput() })
onMounted(() => {
  flow = new LogicFlow({ container: container.value!, grid: { size: 16, visible: true }, history: false, keyboard: { enabled: false }, adjustEdge: false, nodeTextEdit: false, edgeTextEdit: false })
  flow.register({ type: 'business-node', view: BusinessNodeView, model: BusinessNodeModel })
  flow.register({ type: 'trace-edge', view: PolylineEdge, model: TraceEdgeModel })
  flow.on('graph:transform,node:drag', updateMinimap)
  flow.on('node:click', ({ data }: { data: { id: string } }) => { emit('selectNode', data.id); focusCanvas() })
  flow.on('node:dbclick', ({ data }: { data: { id: string } }) => emit('enterLoop', data.id))
  flow.on('edge:click', ({ data }: { data: { id: string } }) => { emit('selectEdge', data.id); focusCanvas() })
  flow.on('blank:click', () => { emit('clearSelection'); focusCanvas() })
  flow.on('node:drop', ({ data }: { data: { id: string } }) => {
    // Drop event data can retain the model from before a render; read the current canvas position.
    const moved = flow?.getNodeModelById(data.id)
    if (!moved || props.readonly) return
    change(doc => { const node = doc.nodes.find(n => n.id === data.id); if (node) { node.x = moved.x; node.y = moved.y } })
    emit('selectNode', data.id); focusCanvas()
  })
  flow.on('edge:add', ({ data }: { data: { id: string; sourceNodeId: string; targetNodeId: string; sourceAnchorId?: string; targetAnchorId?: string } }) => {
    if (rendering || props.readonly || props.modelValue.edges.some(e => e.id === data.id)) return
    if (data.targetAnchorId !== `${data.targetNodeId}::IN`) { ElMessage.warning('请连接到目标节点顶部的输入端口。'); render(); return }
    change(doc => {
      if (!setTarget(doc, data.sourceNodeId, data.sourceAnchorId?.split('::')[1] || 'NEXT', data.targetNodeId)) ElMessage.warning('请选择有效的后续步骤，不能跳回自身或上游步骤。')
    })
  })
  render(); resizeCanvas(); void nextTick(focusInput)
  resize = new ResizeObserver(resizeCanvas); resize.observe(container.value!)
  theme = new MutationObserver(render); theme.observe(document.documentElement, { attributes: true, attributeFilter: ['class', 'data-theme'] })
})
onBeforeUnmount(() => { cancelAnimationFrame(minimapFrame); resize?.disconnect(); theme?.disconnect(); flow?.destroy(); flow = undefined })
defineExpose({ fit, focusNode })
</script>
<style scoped>
.canvas-shell { position: relative; min-width: 0; height: 100%; min-height: 420px; background: var(--yc-color-surface-muted); }
.canvas { height: 100%; min-height: 420px; }
.canvas :deep([data-node-id]:focus-visible) { outline: 2px solid var(--yc-color-primary); outline-offset: 4px; }
.canvas-tools { position: absolute; bottom: 14px; left: 14px; right: 14px; display: flex; flex-wrap: wrap; gap: 6px; }
.canvas-tools .el-button + .el-button { margin-left: 0; }
.canvas-overlays { position: absolute; top: 12px; left: 12px; right: 12px; display: flex; flex-direction: row-reverse; flex-wrap: wrap; align-items: flex-start; gap: 12px; pointer-events: none; }
.canvas-search { order: 1; flex: 1 1 220px; min-width: 0; max-width: 300px; margin-right: auto; pointer-events: auto; }
.canvas-search-results { max-height: 220px; overflow: auto; margin-top: 6px; padding: 6px; background: var(--yc-color-surface); border: 1px solid var(--yc-color-border); border-radius: var(--yc-radius-control); }
.canvas-search-results p { margin: 4px 6px 8px; color: var(--yc-color-text-secondary); font-size: 12px; }
.canvas-search-results button { display: block; width: 100%; padding: 8px; border: 0; border-radius: var(--yc-radius-control); background: transparent; color: var(--yc-color-text); text-align: left; font: inherit; font-size: 13px; overflow-wrap: anywhere; cursor: pointer; }
.canvas-search-results button:hover, .canvas-search-results button:focus-visible { background: var(--el-color-primary-light-9); outline: 1px solid var(--yc-color-primary); }
.canvas-search-results small { display: block; margin-top: 4px; color: var(--yc-color-text-secondary); }
.canvas-shell:focus-visible { outline: 2px solid var(--el-color-primary); outline-offset: -2px; }
@media (max-width: 767px) {
  .canvas-overlays { flex-direction: column; gap: 8px; }
  .canvas-minimap { align-self: flex-end; }
  .canvas-search { order: 0; flex: 0 0 auto; width: 100%; max-width: none; }
  .canvas-tools { left: 8px; right: 8px; bottom: 8px; gap: 4px; }
  .canvas-tools .el-button { flex: 1; min-width: 44px; min-height: 44px; padding: 8px 4px; }
  .canvas-search-results button { min-height: 44px; }
}
</style>
