<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <el-container class="app-layout">
    <button
      v-if="isMobile && mobileMenuOpen"
      type="button"
      class="app-aside-mask"
      aria-label="关闭导航遮罩"
      tabindex="-1"
      @click="closeMobileMenu(true)"
    />

    <el-aside
      id="app-navigation"
      data-testid="app-sidebar"
      :width="asideWidth"
      class="app-aside"
      :class="{
        'is-mobile': isMobile,
        'is-open': mobileMenuOpen,
        'is-collapsed': menuCollapsed
      }"
      :aria-hidden="isMobile && !mobileMenuOpen"
      :inert="isMobile && !mobileMenuOpen"
      :role="isMobile ? 'dialog' : undefined"
      :aria-modal="isMobile && mobileMenuOpen ? true : undefined"
      aria-label="主导航"
      @keydown="handleNavigationKeydown"
    >
      <div class="brand-row">
        <RouterLink class="brand" :to="homePath" aria-label="奕枢 YiCore，返回工作台">
          <img class="brand-mark" src="/yicore-mark.png" alt="" aria-hidden="true" />
          <span v-if="!menuCollapsed" class="brand-name">奕枢 YiCore</span>
        </RouterLink>
        <button
          v-if="isMobile"
          ref="asideCloseRef"
          type="button"
          class="aside-close"
          aria-label="关闭导航"
          @click="closeMobileMenu(true)"
        >
          <el-icon><Close /></el-icon>
        </button>
      </div>

      <div v-if="!menuCollapsed" class="menu-section-label">规则平台</div>
      <el-menu :default-active="activeMenu" :collapse="menuCollapsed" router class="aside-menu" @select="isMobile && closeMobileMenu(true)">
        <NavigationMenu :items="menus" />
      </el-menu>
      <div v-if="!menuCollapsed" class="aside-version">YiCore {{ appVersion }}</div>
    </el-aside>

    <el-container class="app-workspace" :inert="isMobile && mobileMenuOpen" :aria-hidden="isMobile && mobileMenuOpen">
      <el-header class="app-header" height="56px">
        <div class="header-left">
          <el-tooltip :content="navigationLabel" placement="bottom" :disabled="isMobile">
            <span class="header-tooltip-trigger">
              <el-button
                ref="menuToggleRef"
                class="header-icon-button"
                text
                :aria-label="navigationLabel"
                :aria-expanded="isMobile ? mobileMenuOpen : !menuCollapsed"
                aria-controls="app-navigation"
                @click="toggleNavigation"
              >
                <el-icon>
                  <Menu v-if="isMobile" />
                  <Expand v-else-if="menuCollapsed" />
                  <Fold v-else />
                </el-icon>
              </el-button>
            </span>
          </el-tooltip>
          <span class="page-title">{{ currentTitle }}</span>
        </div>

        <div class="header-actions">
          <el-tooltip :content="themeToggleLabel" placement="bottom">
            <span class="header-tooltip-trigger">
              <el-button
                class="header-icon-button"
                text
                :aria-label="themeToggleLabel"
                @click="toggleTheme"
              >
                <el-icon>
                  <Sunny v-if="isDark" />
                  <Moon v-else />
                </el-icon>
              </el-button>
            </span>
          </el-tooltip>

          <el-dropdown trigger="click" @command="handleUserCommand">
            <button class="user-menu" type="button" :aria-label="`${userInitial} ${displayName}，打开用户菜单`">
              <span class="user-avatar" aria-hidden="true">{{ userInitial }}</span> <span class="username">{{ displayName }}</span>
              <el-icon><ArrowDown /></el-icon>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="password">修改密码</el-dropdown-item>
                <el-dropdown-item command="permissions">刷新权限</el-dropdown-item>
                <el-dropdown-item command="logout" :disabled="userStore.loggingOut">
                  <el-icon><SwitchButton /></el-icon>
                  退出登录
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </el-header>

      <el-main class="app-main">
        <el-alert v-if="permissionError" :title="permissionError" type="error" :closable="false" show-icon>
          <el-button link type="primary" @click="refreshPermissions">重试加载权限</el-button>
        </el-alert>
        <el-alert
          v-if="userStore.logoutError"
          data-testid="logout-failure"
          role="alert"
          type="error"
          :title="userStore.logoutError"
          :closable="false"
          show-icon
        >
          <el-button :loading="userStore.loggingOut" :disabled="userStore.loggingOut" @click="userStore.logOut()">
            重试退出
          </el-button>
        </el-alert>
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useMediaQuery } from '@vueuse/core'
import {
  ArrowDown,
  Close,
  Expand,
  Fold,
  Menu,
  Moon,
  Sunny,
  SwitchButton
} from '@element-plus/icons-vue'
import { useWorkspaceTheme } from '@/hooks/core/useWorkspaceTheme'
import { useSessionActivity } from '@/hooks/core/useSessionActivity'
import { useUserStore } from '@/store/modules/user'
import { firstMenuPath, navigationItems } from '@/router/pages'
import NavigationMenu from './NavigationMenu.vue'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
useSessionActivity()
const { isDark, toggleTheme } = useWorkspaceTheme()
const isMobile = useMediaQuery('(max-width: 959px)')
const collapsed = ref(false)
const mobileMenuOpen = ref(false)
const menuToggleRef = ref<{ $el?: HTMLButtonElement }>()
const asideCloseRef = ref<HTMLButtonElement>()
const appVersion = typeof __APP_VERSION__ === 'string' ? __APP_VERSION__ : 'dev'

const menus = computed(() => navigationItems(userStore.session?.menus || [], userStore.hasPermission))
const homePath = computed(() => firstMenuPath(menus.value))
const permissionError = ref('')
let permissionTimer: ReturnType<typeof setInterval> | undefined

const menuCollapsed = computed(() => !isMobile.value && collapsed.value)
const asideWidth = computed(() => (menuCollapsed.value ? '64px' : '220px'))
const activeMenu = computed(() => route.path)
const currentTitle = computed(() => String(route.meta.title || '工作台'))
const displayName = computed(() => {
  const info = userStore.info
  const name =
    (typeof info?.displayName === 'string' && info.displayName) ||
    (typeof info?.username === 'string' && info.username) ||
    ''
  return name || '当前用户'
})
const userInitial = computed(() => displayName.value.trim().slice(0, 1) || '管')
const navigationLabel = computed(() => {
  if (isMobile.value) return mobileMenuOpen.value ? '关闭导航' : '打开导航'
  return menuCollapsed.value ? '展开侧栏' : '收起侧栏'
})
const themeToggleLabel = computed(() =>
  isDark.value ? '切换为浅色模式' : '切换为暗色模式'
)

function toggleNavigation() {
  if (isMobile.value) {
    mobileMenuOpen.value = !mobileMenuOpen.value
    return
  }
  collapsed.value = !collapsed.value
}

async function closeMobileMenu(restoreFocus = false) {
  mobileMenuOpen.value = false
  if (restoreFocus) {
    await nextTick()
    menuToggleRef.value?.$el?.focus()
  }
}

function handleNavigationKeydown(event: KeyboardEvent) {
  if (!isMobile.value || !mobileMenuOpen.value) return
  if (event.key === 'Escape') {
    event.preventDefault()
    event.stopPropagation()
    void closeMobileMenu(true)
  } else if (event.key === 'Tab') {
    const targets = Array.from((event.currentTarget as HTMLElement).querySelectorAll<HTMLElement>(
      'a[href], button:not(:disabled), [tabindex="0"]'
    )).filter(element => element.getClientRects().length > 0)
    const first = targets[0], last = targets.at(-1)
    if ((event.shiftKey && document.activeElement === first) || (!event.shiftKey && document.activeElement === last)) {
      event.preventDefault()
      const target = event.shiftKey ? last : first
      target?.focus()
    }
  }
}

function handleUserCommand(command: string | number | object) {
  if (command === 'logout') void userStore.logOut()
  if (command === 'password') void router.push('/account/password')
  if (command === 'permissions') void refreshPermissions()
}

async function refreshPermissions() {
  if (document.hidden) return
  try {
    const session = await userStore.loadSession()
    permissionError.value = ''
    if (session.mustChangePassword && route.name !== 'ChangePassword') await router.replace('/account/password')
    else if (typeof route.meta.permission === 'string' && !userStore.hasPermission(route.meta.permission)) {
      await router.replace('/forbidden')
    }
  } catch { permissionError.value = '权限暂时无法加载，请重试。' }
}

onMounted(() => {
  permissionTimer = setInterval(() => void refreshPermissions(), 30_000)
  window.addEventListener('focus', refreshPermissions)
  window.addEventListener('yicore:permissions-changed', refreshPermissions)
})
onUnmounted(() => {
  clearInterval(permissionTimer)
  window.removeEventListener('focus', refreshPermissions)
  window.removeEventListener('yicore:permissions-changed', refreshPermissions)
})

watch(
  () => route.fullPath,
  () => {
    mobileMenuOpen.value = false
  }
)

watch(isMobile, (mobile) => {
  if (!mobile) mobileMenuOpen.value = false
})

watch(mobileMenuOpen, async (open) => {
  if (!open) return
  await nextTick()
  asideCloseRef.value?.focus({ preventScroll: true })
})
</script>

<style scoped>
.app-layout {
  height: 100vh;
  height: 100dvh;
  overflow: hidden;
  background: var(--yc-color-page);
}

.app-aside {
  position: relative;
  z-index: 30;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  border-right: 1px solid var(--yc-color-border);
  background: var(--yc-color-sidebar);
  transition: width var(--yc-duration-normal) var(--yc-ease-out),
    transform var(--yc-duration-normal) var(--yc-ease-out);
}

.brand-row {
  display: flex;
  align-items: center;
  min-height: 56px;
  flex-shrink: 0;
  border-bottom: 1px solid var(--yc-color-border);
}

.brand {
  display: flex;
  align-items: center;
  gap: 10px;
  height: 56px;
  min-width: 0;
  flex: 1 1 auto;
  padding: 0 16px;
  color: var(--yc-color-text);
  font-weight: 700;
  text-decoration: none;
  white-space: nowrap;
}

.app-aside.is-collapsed .brand {
  justify-content: center;
  padding: 0;
}

.aside-close {
  display: grid;
  width: 44px;
  height: 44px;
  flex: 0 0 44px;
  margin-right: 6px;
  place-items: center;
  border: 0;
  border-radius: var(--yc-radius-control);
  background: transparent;
  color: var(--yc-color-text-secondary);
  cursor: pointer;
}

.aside-close:hover {
  background: var(--yc-color-fill-hover);
  color: var(--yc-color-text);
}

.brand-mark {
  display: block;
  width: 28px;
  height: 28px;
  flex: 0 0 28px;
  border-radius: 5px;
  object-fit: cover;
}

.brand-name,
.page-title,
.username {
  letter-spacing: 0;
}

.menu-section-label {
  padding: 18px 20px 8px;
  color: var(--yc-color-text-muted);
  font-size: 12px;
  font-weight: 600;
}

.aside-menu {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  overflow-x: hidden;
  overscroll-behavior: contain;
  border-right: 0;
  background: transparent;
}

.aside-menu :deep(.el-menu-item) {
  height: 40px;
  margin: 2px 8px;
  border-radius: 5px;
  color: var(--yc-color-text-secondary);
}

.aside-menu :deep(.el-menu-item:hover) {
  background: var(--yc-color-fill-hover);
}

.aside-menu :deep(.el-menu-item.is-active) {
  background: var(--yc-color-primary-soft);
  color: var(--yc-color-primary-hover);
  font-weight: 650;
}

.aside-version {
  flex-shrink: 0;
  margin: 0 16px;
  padding: 12px 4px;
  border-top: 1px solid var(--yc-color-border);
  color: var(--yc-color-text-muted);
  font-size: 12px;
}

.app-workspace {
  min-width: 0;
}

.app-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  border-bottom: 1px solid var(--yc-color-border);
  background: var(--yc-color-surface);
  padding: 0 16px;
}

.header-left {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}

.header-icon-button {
  width: 34px;
  height: 34px;
  color: var(--yc-color-text-secondary);
}

.header-tooltip-trigger {
  display: inline-flex;
}

.header-actions {
  display: flex;
  align-items: center;
  gap: 4px;
}

.page-title {
  overflow: hidden;
  color: var(--yc-color-text);
  font-size: 15px;
  font-weight: 650;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.user-menu {
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 36px;
  padding: 4px 6px;
  border: 0;
  border-radius: var(--yc-radius-control);
  background: transparent;
  color: var(--yc-color-text-secondary);
  cursor: pointer;
}

.user-menu:hover {
  background: var(--yc-color-fill-hover);
}

.user-avatar {
  display: grid;
  width: 28px;
  height: 28px;
  padding-bottom: 2px;
  place-items: center;
  border-radius: 50%;
  background: var(--yc-color-primary-soft);
  color: var(--yc-color-primary-hover);
  font-size: 12px;
  font-weight: 750;
  text-transform: uppercase;
}

.username {
  max-width: 160px;
  overflow: hidden;
  font-size: 13px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.app-main {
  overflow: auto;
  padding: 16px;
  background: var(--yc-color-page);
}

.app-aside-mask {
  position: fixed;
  z-index: 20;
  inset: 0;
  border: 0;
  background: rgba(23, 32, 51, 0.42);
}

@media (max-width: 959px) {
  .app-aside.is-mobile {
    position: fixed;
    inset: 0 auto 0 0;
    width: min(82vw, 280px) !important;
    transform: translateX(-100%);
    padding-top: env(safe-area-inset-top);
    padding-bottom: env(safe-area-inset-bottom);
  }

  .app-aside.is-mobile.is-open {
    transform: translateX(0);
    box-shadow: 4px 0 8px rgba(23, 32, 51, 0.16);
  }

  .app-header {
    padding: 0 12px;
  }

  .app-main {
    padding: 12px;
    padding-bottom: max(12px, env(safe-area-inset-bottom));
  }

  .header-icon-button {
    width: 44px;
    height: 44px;
  }

  .user-menu {
    min-height: 44px;
  }

  .aside-menu :deep(.el-menu-item),
  .aside-menu :deep(.el-sub-menu__title) {
    min-height: 44px;
  }

  .username {
    display: none;
  }
}
</style>
