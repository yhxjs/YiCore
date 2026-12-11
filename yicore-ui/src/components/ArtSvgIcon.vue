<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <span v-if="icon" class="art-svg-icon inline-flex items-center" v-bind="$attrs">
    <component :is="localIcon" v-if="localIcon" width="1em" height="1em" />
    <Icon v-else :icon="icon" />
  </span>
</template>

<script setup lang="ts">
  import { computed, type Component } from 'vue'
  import {
    ArrowDown,
    Camera,
    Close,
    Connection,
    EditPen,
    RefreshLeft,
    RefreshRight,
    Tickets
  } from '@element-plus/icons-vue'
  import { Icon } from '@iconify/vue'

  defineOptions({ name: 'ArtSvgIcon', inheritAttrs: false })
  const props = defineProps<{ icon?: string }>()

  const localIcons: Record<string, Component> = {
    'ri:arrow-down-s-line': ArrowDown,
    'ri:arrow-go-back-line': RefreshLeft,
    'ri:arrow-go-forward-line': RefreshRight,
    'ri:close-line': Close,
    'ri:file-list-3-line': Tickets,
    'ri:flow-chart': Connection,
    'ri:screenshot-2-line': Camera,
    'ri:text': EditPen
  }
  const localIcon = computed(() => props.icon ? localIcons[props.icon] : undefined)
</script>
