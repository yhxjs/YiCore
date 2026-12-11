<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div class="canvas-minimap">
    <span class="minimap-caption">小地图 · 当前层</span>
    <svg ref="map" :viewBox="`${bounds.x} ${bounds.y} ${bounds.width} ${bounds.height}`" role="img" aria-label="当前画布小地图" tabindex="0"
      @pointerdown="startDrag" @pointermove="drag" @pointerup="endDrag" @pointercancel="endDrag" @lostpointercapture="endDrag" @keydown="keydown">
      <title>点击或拖动定位，方向键平移，Home 适应画布</title>
      <polyline v-for="edge in edges" :key="edge.id" :points="edge.points" class="minimap-edge" />
      <rect v-for="node in nodes" :key="node.id" :data-minimap-node="node.id" :x="node.x - node.width / 2" :y="node.y - node.height / 2"
        :width="node.width" :height="node.height" :stroke="node.stroke" :class="['minimap-node', { selected: node.selected }]" rx="6" />
      <rect class="minimap-viewport" :x="viewport.x" :y="viewport.y" :width="viewport.width" :height="viewport.height" />
    </svg>
  </div>
</template>
<script setup lang="ts">
import { computed, ref } from 'vue'
interface Bounds { x: number; y: number; width: number; height: number }
const props = defineProps<{
  nodes: (Bounds & { id: string; selected: boolean; stroke: string })[]
  edges: { id: string; points: string }[]
  viewport: Bounds
}>()
const emit = defineEmits<{ navigate: [point: { x: number; y: number }]; fit: [] }>()
const map = ref<SVGSVGElement>(), dragBounds = ref<Bounds>()
const bounds = computed(() => {
  if (dragBounds.value) return dragBounds.value
  const x = Math.min(props.viewport.x, ...props.nodes.map(n => n.x - n.width / 2)) - 40
  const y = Math.min(props.viewport.y, ...props.nodes.map(n => n.y - n.height / 2)) - 40
  return { x, y, width: Math.max(props.viewport.x + props.viewport.width, ...props.nodes.map(n => n.x + n.width / 2)) - x + 40,
    height: Math.max(props.viewport.y + props.viewport.height, ...props.nodes.map(n => n.y + n.height / 2)) - y + 40 }
})
let pointer: { id: number; offsetX: number; offsetY: number; x: number; y: number; moved: boolean } | undefined
function point(event: PointerEvent) {
  const matrix = map.value?.getScreenCTM()
  return matrix ? new DOMPoint(event.clientX, event.clientY).matrixTransform(matrix.inverse()) : undefined
}
function startDrag(event: PointerEvent) {
  if (event.button !== 0 || pointer || !map.value) return
  const position = point(event); if (!position) return
  // Focusing a partially visible minimap must not scroll it between pointer coordinates.
  event.preventDefault(); map.value.focus({ preventScroll: true }); dragBounds.value = { ...bounds.value }
  const inViewport = event.target instanceof Element && event.target.classList.contains('minimap-viewport')
  pointer = { id: event.pointerId, offsetX: inViewport ? position.x - props.viewport.x - props.viewport.width / 2 : 0,
    offsetY: inViewport ? position.y - props.viewport.y - props.viewport.height / 2 : 0, x: event.clientX, y: event.clientY, moved: false }
  map.value.setPointerCapture(event.pointerId); drag(event)
}
function drag(event: PointerEvent) {
  if (pointer?.id !== event.pointerId) return
  if (Math.hypot(event.clientX - pointer.x, event.clientY - pointer.y) > 3) pointer.moved = true
  const position = point(event)
  if (position) emit('navigate', { x: position.x - pointer.offsetX, y: position.y - pointer.offsetY })
}
function endDrag(event: PointerEvent) {
  if (pointer?.id !== event.pointerId) return
  if (event.type === 'pointerup' && !pointer.moved) { const position = point(event); if (position) emit('navigate', { x: position.x, y: position.y }) }
  pointer = undefined; dragBounds.value = undefined
}
function keydown(event: KeyboardEvent) {
  const delta: Record<string, [number, number]> = { ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1] }
  const move = delta[event.key]
  if (!move && event.key !== 'Home') return
  event.preventDefault(); event.stopPropagation()
  if (move) emit('navigate', { x: props.viewport.x + props.viewport.width * (0.5 + move[0] * 0.2), y: props.viewport.y + props.viewport.height * (0.5 + move[1] * 0.2) })
  else emit('fit')
}
</script>
<style scoped>
.canvas-minimap { flex-shrink: 0; width: min(176px, 100%); border: 1px solid var(--yc-color-border); border-radius: var(--yc-radius-control); background: var(--yc-color-surface); overflow: hidden; pointer-events: auto; }
.minimap-caption { display: block; padding: 5px 8px; font-size: 11px; color: var(--yc-color-text-secondary); border-bottom: 1px solid var(--yc-color-border); }
svg { display: block; width: 100%; aspect-ratio: 1.6; cursor: crosshair; touch-action: none; }
svg:focus-visible { outline: 2px solid var(--yc-color-primary); outline-offset: -2px; }
.minimap-edge { fill: none; stroke: var(--yc-color-text-secondary); stroke-width: 1; vector-effect: non-scaling-stroke; }
.minimap-node { fill: var(--yc-color-surface-muted); stroke-width: 1; vector-effect: non-scaling-stroke; }
.minimap-node.selected { fill: var(--el-color-primary-light-8); stroke-width: 2; }
.minimap-viewport { fill: var(--el-color-primary-light-8); fill-opacity: 0.3; stroke: var(--yc-color-primary); stroke-width: 1; vector-effect: non-scaling-stroke; cursor: move; }
</style>
