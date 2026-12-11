/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import { isAxiosError } from 'axios'
import { fetchAuthStatus } from '@/api/auth'
import { UnauthorizedError } from '@/utils/http'
import AppLayout from '@/layout/AppLayout.vue'
import { useUserStore } from '@/store/modules/user'
import { firstMenuPath, navigationItems, registeredPages } from './pages'

const routes: RouteRecordRaw[] = [
  {
    path: '/init',
    name: 'Init',
    component: () => import('@/views/auth/InitPage.vue'),
    meta: { public: true }
  },
  {
    path: '/login',
    name: 'Login',
    component: () => import('@/views/auth/LoginPage.vue'),
    meta: { public: true }
  },
  {
    path: '/service-unavailable',
    name: 'ServiceUnavailable',
    component: () => import('@/views/auth/ServiceUnavailablePage.vue'),
    meta: { public: true }
  },
  {
    path: '/',
    component: AppLayout,
    meta: { requiresAuth: true },
    children: [
      { path: '', name: 'Home', component: () => import('@/views/auth/ForbiddenPage.vue') },
      ...Object.entries(registeredPages).map(([name, page]) => ({
        path: page.path.slice(1), name, component: page.component,
        meta: { title: page.title, permission: page.permission }
      })),
      { path: 'forbidden', name: 'Forbidden', component: () => import('@/views/auth/ForbiddenPage.vue'), meta: { title: '访问权限' } },
      { path: 'account/password', name: 'ChangePassword', component: () => import('@/views/auth/ChangePasswordPage.vue'), meta: { title: '修改密码' } }
    ]
  },
  { path: '/:pathMatch(.*)*', redirect: '/' }
]

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes
})

router.beforeEach(async (to, _from, next) => {
  // 故障页不再次探测状态，避免重定向时重复请求；重试由页面触发。
  if (to.name === 'ServiceUnavailable') {
    next()
    return
  }

  // 登录页用查询参数承载一次探测失败，避免重定向后立即再次请求。
  if (to.path === '/login' && to.query.authStatus === 'unavailable') {
    next()
    return
  }

  try {
    const status = await fetchAuthStatus()

    if (!status.initialized && to.path !== '/init') {
      next({ path: '/init' })
      return
    }

    if (status.initialized && to.path === '/init') {
      next({ path: '/login' })
      return
    }

    const authenticated = status.authenticated === true

    const needsAuth = to.matched.some((r) => r.meta.requiresAuth)
    if (needsAuth && !authenticated) {
      next({ path: '/login', query: { redirect: to.fullPath } })
      return
    }

    if (authenticated && (needsAuth || to.path === '/login')) {
      const user = useUserStore()
      const session = await user.loadSession()
      if (session.mustChangePassword && to.name !== 'ChangePassword') {
        next({ name: 'ChangePassword' })
        return
      }
      if (to.path === '/login' || to.path === '/') {
        next({ path: firstMenuPath(navigationItems(session.menus, user.hasPermission)) })
        return
      }
      if (typeof to.meta.permission === 'string' && !user.hasPermission(to.meta.permission)) {
        next({ name: 'Forbidden' })
        return
      }
    }

    next()
  } catch (error: unknown) {
    const isUnauthorized = error instanceof UnauthorizedError
      || (isAxiosError(error) && error.response?.status === 401)

    if (isUnauthorized) {
      if (to.path === '/login') next()
      else next({ path: '/login', query: { redirect: to.fullPath } })
      return
    }

    if (to.path === '/login') {
      next({
        path: '/login',
        query: { ...to.query, authStatus: 'unavailable' }
      })
      return
    }

    if (to.path === '/init') {
      next({
        path: '/service-unavailable',
        query: { redirect: to.fullPath }
      })
      return
    }

    next({
      path: '/login',
      query: { redirect: to.fullPath, authStatus: 'unavailable' }
    })
  }
})

export default router
