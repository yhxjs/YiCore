/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import request from '@/utils/http'
import { collectLoginSignals } from './login-signals'

export interface AuthStatus {
  initialized: boolean
  /** 服务端判定当前请求是否携带有效会话（HttpOnly Cookie 或 Bearer 头）。 */
  authenticated: boolean
}

export interface LoginResult {
  username: string
  userId: string
  mustChangePassword: boolean
}

export interface AuthCredential {
  username: string
  password: string
}

/** 初始化状态缓存：缓存 Promise 本身，首屏并发调用天然共享同一请求 */
let authStatusCache: Promise<AuthStatus> | null = null

export function clearAuthStatusCache() {
  authStatusCache = null
}

export function fetchAuthStatus(force = false): Promise<AuthStatus> {
  if (!force && authStatusCache) return authStatusCache
  const pending = request
    .get<AuthStatus>({ url: '/api/auth/status' })
    .catch((error) => {
      if (authStatusCache === pending) authStatusCache = null
      throw error
    })
  authStatusCache = pending
  return pending
}

export function initAdmin(data: AuthCredential, bootstrapToken: string) {
  return request.post<void>({
    url: '/api/auth/init',
    data,
    headers: { 'X-Bootstrap-Token': bootstrapToken }
  })
}

/** 浏览器会话由 HttpOnly Cookie 承载。 */
export async function login(data: AuthCredential) {
  const result = await request.post<LoginResult>({
    url: '/api/auth/login',
    data: { ...data, ...collectLoginSignals() }
  })
  // 服务端已建立新 Cookie 会话，路由守卫必须重新探测登录前缓存的状态。
  clearAuthStatusCache()
  return result
}

/** 活跃续期：服务端验证现有会话，再更新 HttpOnly Cookie，不向 JS 返回 JWT。 */
export function refreshSession(signal?: AbortSignal) {
  return request.post<void>({ url: '/api/auth/refresh', signal })
}

export function logout(signal?: AbortSignal) {
  return request.post<void>({ url: '/api/auth/logout', signal })
}
