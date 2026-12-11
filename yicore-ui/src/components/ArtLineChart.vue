<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div
    data-testid="art-line-chart"
    class="art-line-chart"
    :style="{ height: height || '16rem' }"
    :aria-busy="loading ? 'true' : 'false'"
  >
    <div
      v-if="loading"
      data-testid="art-line-chart-loading"
      class="art-line-chart__state art-line-chart__loading"
      aria-label="正在加载趋势数据"
    >
      <span class="art-line-chart__loading-bar" />
      <span class="art-line-chart__loading-bar art-line-chart__loading-bar--short" />
    </div>

    <div
      v-else-if="!hasData"
      data-testid="art-line-chart-empty"
      class="art-line-chart__state art-line-chart__empty"
    >
      暂无趋势数据
    </div>

    <svg
      v-else
      class="art-line-chart__svg"
      role="img"
      :aria-label="chartAriaLabel"
      viewBox="0 0 720 240"
      preserveAspectRatio="none"
    >
      <g class="art-line-chart__grid" aria-hidden="true">
        <line
          v-for="tick in yTicks"
          :key="tick.value"
          :x1="chart.left"
          :x2="chart.width - chart.right"
          :y1="tick.y"
          :y2="tick.y"
        />
        <line
          v-if="showAxisLine"
          :x1="chart.left"
          :x2="chart.left"
          :y1="chart.top"
          :y2="chart.height - chart.bottom"
          class="art-line-chart__axis"
        />
        <line
          v-if="showAxisLine"
          :x1="chart.left"
          :x2="chart.width - chart.right"
          :y1="chart.height - chart.bottom"
          :y2="chart.height - chart.bottom"
          class="art-line-chart__axis"
        />
      </g>

      <g v-for="(series, seriesIndex) in renderedSeries" :key="series.name + seriesIndex">
        <g v-for="(segment, segmentIndex) in series.segments" :key="segmentIndex">
          <polygon
            v-if="segment.areaPoints"
            :points="segment.areaPoints"
            class="art-line-chart__area"
            :style="{ fill: series.color, opacity: series.areaOpacity }"
            aria-hidden="true"
          />
          <polyline
            :data-testid="'art-line-path-' + seriesIndex + (segmentIndex ? '-' + segmentIndex : '')"
            :points="segment.points"
            class="art-line-chart__line"
            :style="{ stroke: series.color }"
            fill="none"
            aria-hidden="true"
          />
          <circle
            v-if="segment.singlePoint"
            class="art-line-chart__point"
            :cx="segment.singlePoint.x"
            :cy="segment.singlePoint.y"
            r="3"
            :style="{ fill: series.color }"
            aria-hidden="true"
          />
        </g>
      </g>

      <g class="art-line-chart__labels" aria-hidden="true">
        <text
          v-for="label in visibleXAxisLabels"
          :key="label.key"
          :data-testid="'art-line-label-' + label.index"
          :x="label.x"
          :y="chart.height - 10"
          text-anchor="middle"
        >{{ label.text }}</text>
        <text
          v-for="tick in yTicks"
          :key="'y-' + tick.value"
          :x="chart.left - 8"
          :y="tick.y + 3"
          text-anchor="end"
        >{{ tick.label }}</text>
      </g>

      <g v-if="showLegend && renderedSeries.length > 1" class="art-line-chart__legend" aria-hidden="true">
        <g v-for="(series, seriesIndex) in renderedSeries" :key="'legend-' + series.name + seriesIndex">
          <circle :cx="chart.left + seriesIndex * 112" cy="10" r="3" :style="{ fill: series.color }" />
          <text :x="chart.left + 8 + seriesIndex * 112" y="13">{{ series.name }}</text>
        </g>
      </g>
    </svg>
    <table v-if="hasData && !loading" class="art-line-chart__data">
      <caption>{{ chartAriaLabel }}</caption>
      <thead>
        <tr>
          <th scope="col">时间</th>
          <th v-for="(series, index) in normalizedSeries" :key="index" scope="col">{{ series.name }}</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="(label, index) in xAxisData.slice(0, pointCount)" :key="index">
          <th scope="row">{{ label }}</th>
          <td v-for="(series, seriesIndex) in normalizedSeries" :key="seriesIndex">{{ series.data[index] ?? '无数据' }}</td>
        </tr>
      </tbody>
    </table>
  </div>
</template>

<script setup lang="ts">
  import { computed } from 'vue'
  import type { LineDataItem } from '@/types/component/chart'

  defineOptions({ name: 'ArtLineChart' })

  const props = withDefaults(
    defineProps<{
      height?: string
      data?: LineDataItem[]
      xAxisData?: string[]
      showAreaColor?: boolean
      showLegend?: boolean
      showAxisLine?: boolean
      loading?: boolean
    }>(),
    {
      height: '16rem',
      data: () => [],
      xAxisData: () => [],
      showAreaColor: false,
      showLegend: false,
      showAxisLine: false,
      loading: false
    }
  )

  const chart = {
    width: 720,
    height: 240,
    left: 42,
    right: 18,
    top: 18,
    bottom: 34
  }

  const chartColors = [
    'var(--yc-color-chart-1, var(--yc-color-primary))',
    'var(--yc-color-chart-2, var(--yc-color-success))'
  ]

  interface NormalizedSeries {
    name: string
    data: (number | null)[]
    showAreaColor: boolean
    areaStyle?: LineDataItem['areaStyle']
  }

  interface RenderedSeries extends NormalizedSeries {
    segments: {
      points: string
      areaPoints?: string
      singlePoint?: { x: number; y: number }
    }[]
    color: string
    areaOpacity: number
  }

  interface AxisLabel {
    key: string
    index: number
    text: string
    x: number
  }

  interface AxisTick {
    value: number
    label: string
    y: number
  }

  const normalizedSeries = computed<NormalizedSeries[]>(() => props.data.map(item => ({
    name: item.name,
    data: item.data.map(value => Number.isFinite(value) ? value : null),
    showAreaColor: item.showAreaColor ?? props.showAreaColor,
    areaStyle: item.areaStyle
  })))

  const pointCount = computed(() => Math.max(
    0,
    Math.max(...normalizedSeries.value.map(series => series.data.length), 0)
  ))

  const hasData = computed(() => pointCount.value > 0 && props.xAxisData.length > 0)

  const valueRange = computed(() => {
    const values = normalizedSeries.value.flatMap(series => series.data)
      .filter((value): value is number => value !== null)
    if (values.length === 0) return { min: 0, max: 1 }
    const min = Math.min(...values)
    const max = Math.max(...values)
    return min === max ? { min: min - 1, max: max + 1 } : { min, max }
  })

  const xPosition = (index: number, count: number) => {
    const width = chart.width - chart.left - chart.right
    if (count <= 1) return chart.left + width / 2
    return chart.left + (index / (count - 1)) * width
  }

  const yPosition = (value: number) => {
    const plotHeight = chart.height - chart.top - chart.bottom
    const ratio = (value - valueRange.value.min) / (valueRange.value.max - valueRange.value.min)
    return chart.top + (1 - ratio) * plotHeight
  }

  const chartColor = (seriesIndex: number): string => {
    const color = chartColors[seriesIndex % chartColors.length]
    return color ?? chartColors[0] ?? ''
  }

  const renderedSeries = computed<RenderedSeries[]>(() => normalizedSeries.value.map((series, seriesIndex) => {
    const count = Math.max(series.data.length, 1)
    const groups: { x: number; y: number }[][] = []
    let current: { x: number; y: number }[] = []
    for (const [index, value] of series.data.entries()) {
      if (value === null) {
        current = []
      } else {
        if (current.length === 0) groups.push(current)
        current.push({ x: xPosition(index, count), y: yPosition(value) })
      }
    }
    const baseline = chart.height - chart.bottom
    const segments = groups.map(group => {
      const points = group.map(point => `${point.x},${point.y}`).join(' ')
      return {
        points,
        areaPoints: series.showAreaColor && group.length > 1
          ? `${group[0]!.x},${baseline} ${points} ${group[group.length - 1]!.x},${baseline}`
          : undefined,
        singlePoint: group.length === 1 ? group[0] : undefined
      }
    })
    const areaOpacity = series.areaStyle?.startOpacity ?? 0.12
    return {
      ...series,
      segments,
      color: chartColor(seriesIndex),
      areaOpacity
    }
  }))

  const visibleXAxisLabels = computed<AxisLabel[]>(() => {
    const labels = props.xAxisData.slice(0, pointCount.value)
    if (labels.length === 0) return []
    const indexes = labels.length <= 6
      ? labels.map((_label, index) => index)
      : [0, Math.ceil((labels.length - 1) / 2), labels.length - 1]
    return indexes.map(index => {
      const text = labels[index] ?? ''
      return {
        key: `${text}-${index}`,
        index,
        text,
        x: xPosition(index, Math.max(labels.length, 1))
      }
    })
  })

  const yTicks = computed<AxisTick[]>(() => {
    const values = [valueRange.value.max, (valueRange.value.max + valueRange.value.min) / 2, valueRange.value.min]
    const plotHeight = chart.height - chart.top - chart.bottom
    return values.map((value, index) => ({
      value,
      label: Number.isInteger(value) ? String(value) : value.toFixed(1),
      y: chart.top + (plotHeight / 2) * index
    }))
  })

  const chartAriaLabel = computed(() => {
    const names = normalizedSeries.value.map(series => series.name).join('、')
    return `趋势图：${names}`
  })
</script>

<style scoped>
  .art-line-chart {
    position: relative;
    width: 100%;
    min-height: 160px;
    overflow: hidden;
    border: 1px solid var(--yc-color-border);
    border-radius: var(--yc-radius-control);
    background: var(--yc-color-surface);
  }

  .art-line-chart__svg {
    display: block;
    width: 100%;
    height: 100%;
  }

  .art-line-chart__data {
    position: absolute;
    width: 1px;
    height: 1px;
    padding: 0;
    overflow: hidden;
    clip-path: inset(50%);
    white-space: nowrap;
  }

  .art-line-chart__state {
    display: grid;
    width: 100%;
    height: 100%;
    min-height: inherit;
    place-content: center;
    color: var(--yc-color-text-muted);
    font-size: 13px;
  }

  .art-line-chart__loading {
    gap: 8px;
    align-content: center;
    justify-items: center;
  }

  .art-line-chart__loading-bar {
    display: block;
    width: 52%;
    height: 8px;
    border-radius: 3px;
    background: var(--yc-color-border);
  }

  .art-line-chart__loading-bar--short {
    width: 34%;
  }

  .art-line-chart__grid line {
    stroke: var(--yc-color-chart-grid, var(--yc-color-border));
    stroke-width: 1;
  }

  .art-line-chart__grid .art-line-chart__axis {
    stroke: var(--yc-color-border-strong);
  }

  .art-line-chart__line {
    stroke-width: 3;
    stroke-linecap: round;
    stroke-linejoin: round;
    vector-effect: non-scaling-stroke;
  }

  .art-line-chart__area {
    pointer-events: none;
  }

  .art-line-chart__labels text,
  .art-line-chart__legend text {
    fill: var(--yc-color-text-muted);
    font-family: var(--yc-font-sans);
    font-size: 11px;
  }

  .art-line-chart__legend {
    display: block;
  }

  @media (prefers-reduced-motion: reduce) {
    .art-line-chart__line,
    .art-line-chart__area {
      transition: none;
    }
  }
</style>
