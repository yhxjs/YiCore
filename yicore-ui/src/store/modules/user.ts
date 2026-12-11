/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { resolveLoginPath, UnauthorizedError } from '@/utils/http'
import { isAxiosError } from 'axios'
import { defineStore } from 'pinia'
import { ref } from 'vue'
import { clearAuthStatusCache, logout as callServerLogout } from '@/api/auth'
import { clearLoginSignals } from '@/api/login-signals'
import { fetchSession, type SessionInfo } from '@/api/system'

const USERNAME_KEY = 'yicore_username'
const USER_ID_KEY = 'yicore_user_id'

/** 浏览器禁用站点数据时 localStorage 访问会抛异常，读取失败按无缓存身份处理。 */
function readStoredIdentity(key: string): string | undefined {
  try {
    return localStorage.getItem(key) || undefined
  } catch {
    return undefined
  }
}

export interface UserInfo {
  userId?: string
  username?: string
  displayName?: string
  [key: string]: unknown
}

export const useUserStore = defineStore(
  'userStore',
  () => {
    const isLogin = ref(false)
    const loggingOut = ref(false)
    const logoutError = ref('')
    const session = ref<SessionInfo | null>(null)
    let sessionRequest: Promise<SessionInfo> | null = null
    let sessionGeneration = 0
    const info = ref<Partial<UserInfo>>({
      userId: readStoredIdentity(USER_ID_KEY),
      username: readStoredIdentity(USERNAME_KEY)
    })

    const setUserInfo = (newInfo: Partial<UserInfo>) => {
      info.value = { ...info.value, ...newInfo }
      try {
        if (newInfo.username) {
          localStorage.setItem(USERNAME_KEY, newInfo.username)
        }
        if (newInfo.userId != null) {
          localStorage.setItem(USER_ID_KEY, String(newInfo.userId))
        }
      } catch {
        // 身份缓存可选；站点数据被禁用或配额已满时仍保留内存身份并完成登录。
      }
    }

    const setLoginStatus = (status: boolean) => {
      isLogin.value = status
    }

    const hasPermission = (permission: string): boolean => !!session.value
      && !session.value.mustChangePassword
      && (session.value.superAdmin || session.value.permissions.includes(permission))

    // 只合并并发请求；每次导航重新读取，不能长期缓存被撤销的权限。
    const loadSession = (): Promise<SessionInfo> => {
      if (sessionRequest) return sessionRequest
      const generation = sessionGeneration
      const pending = fetchSession().then((value) => {
        if (generation !== sessionGeneration) throw new UnauthorizedError('会话已失效')
        session.value = value
        setUserInfo({ userId: value.userId, username: value.username, displayName: value.displayName })
        isLogin.value = true
        return value
      }).catch((error: unknown) => {
        if (generation === sessionGeneration) session.value = null
        throw error
      }).finally(() => {
        if (sessionRequest === pending) sessionRequest = null
      })
      sessionRequest = pending
      return pending
    }

    const clearToken = () => {
      isLogin.value = false
      sessionGeneration++
      sessionRequest = null
      session.value = null
    }

    // 仅在服务端确认退出成功或会话已失效（401）后清理；HttpOnly Cookie 无法由 JS 删除。
    const expireSession = () => {
      clearAuthStatusCache()
      clearToken()
      info.value = {}
      logoutError.value = ''
      for (const key of [USERNAME_KEY, USER_ID_KEY]) {
        try {
          localStorage.removeItem(key)
        } catch {
          // 清理可选缓存失败不能阻断会话、内存状态及其他缓存的清理。
        }
      }
      clearLoginSignals()
    }

    const logOut = async (): Promise<boolean> => {
      if (loggingOut.value) return false
      loggingOut.value = true
      const controller = new AbortController()
      let timer: ReturnType<typeof setTimeout> | undefined
      try {
        await Promise.race([
          callServerLogout(controller.signal),
          new Promise<never>((_resolve, reject) => {
            timer = setTimeout(() => {
              reject(new Error('logout timeout'))
              controller.abort()
            }, 1500)
          })
        ])
      } catch (error: unknown) {
        const alreadyExpired = error instanceof UnauthorizedError
          || (isAxiosError(error) && error.response?.status === 401)
        if (!alreadyExpired) {
          logoutError.value = controller.signal.aborted
            ? '退出请求超时，会话可能仍有效，请重试退出'
            : '退出失败，会话可能仍有效，请重试退出'
          return false
        }
      } finally {
        clearTimeout(timer)
        loggingOut.value = false
      }
      expireSession()
      if (typeof window !== 'undefined') {
        const loginPath = resolveLoginPath()
        if (!window.location.pathname.startsWith(loginPath)) {
          window.location.href = loginPath
        }
      }
      return true
    }

    return {
      isLogin,
      info,
      loggingOut,
      logoutError,
      session,
      hasPermission,
      loadSession,
      setUserInfo,
      setLoginStatus,
      clearToken,
      expireSession,
      logOut
    }
  }
)
