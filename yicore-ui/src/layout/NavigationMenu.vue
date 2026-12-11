<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <template v-for="item in items" :key="item.id">
    <ElSubMenu v-if="item.children.length" :index="`directory:${item.id}`">
      <template #title><ElIcon><Folder /></ElIcon><span>{{ item.title }}</span></template>
      <NavigationMenu :items="item.children" />
    </ElSubMenu>
    <ElMenuItem v-else-if="item.path" :index="item.path">
      <ElIcon><Document /></ElIcon><template #title>{{ item.title }}</template>
    </ElMenuItem>
  </template>
</template>
<script setup lang="ts">
import { Document, Folder } from '@element-plus/icons-vue'
import type { NavigationItem } from '@/router/pages'
defineProps<{ items: NavigationItem[] }>()
</script>
