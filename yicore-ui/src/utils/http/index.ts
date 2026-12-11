/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import axios, { type AxiosRequestConfig, type AxiosResponse, type InternalAxiosRequestConfig } from 'axios'
import { ElMessage } from 'element-plus'
import { useUserStore } from '@/store/modules/user'
import { parseBaseResponse } from '@/types/common/response'

const REQUEST_TIMEOUT = 30000

export class UnauthorizedError extends Error {
  constructor(message: string) {
    super(message)
    this.name = 'UnauthorizedError'
  }
}

/** 业务失败（envelope code !== 200）：调用方按 code 细分处理（如乐观锁冲突提示刷新重试）。 */
export class ApiError extends Error {
  readonly code: number
  readonly data: unknown

  constructor(code: number, message: string, data?: unknown) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.data = data
  }
}

type RequestConfig = AxiosRequestConfig

const { VITE_API_URL } = import.meta.env

const getBaseURL = (): string => {
  return ((VITE_API_URL as string) || '').trim()
}

export const resolveApiUrl = (path: string, base = getBaseURL()): string => {
  const normalizedBase = base.replace(/\/+$/, '')
  const normalizedPath = path.startsWith('/') ? path : `/${path}`
  return `${normalizedBase}${normalizedPath}`
}

const axiosInstance = axios.create({
  timeout: REQUEST_TIMEOUT,
  baseURL: getBaseURL(),
  // 跨域部署时携带服务端写入的 HttpOnly 会话 Cookie
  withCredentials: true,
  validateStatus: (status) => status >= 200 && status < 300
})

axiosInstance.interceptors.request.use(
  (request: InternalAxiosRequestConfig) => {
    if (request.data && !(request.data instanceof FormData) && !request.headers['Content-Type']) {
      request.headers.set('Content-Type', 'application/json')
    }
    return request
  },
  (error) => Promise.reject(error)
)

/** 登录跳转沿用部署基路径。 */
export const resolveLoginPath = (base = (import.meta.env.BASE_URL as string) || '/'): string => {
  const normalizedBase = base.endsWith('/') ? base : `${base}/`
  return `${normalizedBase}login`
}

let handling401 = false

/** 会话过期统一处理：并发请求同时命中 401 时只登出/提示/跳转一次。 */
const handleSessionExpired = (msg: string): void => {
  if (handling401) return
  handling401 = true
  try {
    try {
      useUserStore().expireSession()
    } catch {
      /* ignore */
    }
    ElMessage.error(msg || '未授权，请重新登录')
    redirectToLogin()
  } finally {
    // 整页跳转后本上下文即销毁；跳转被排除（已在登录页）时 1s 后复位允许重试
    window.setTimeout(() => {
      handling401 = false
    }, 1000)
  }
}

const redirectToLogin = (): void => {
  if (typeof window === 'undefined') return
  const current = window.location
  const loginPath = resolveLoginPath()
  const loginUrl = new URL(loginPath, current.origin)
  if (current.pathname.startsWith(loginUrl.pathname)) return
  const basePath = loginUrl.pathname.slice(0, -'login'.length)
  const routePath = current.pathname.startsWith(basePath)
    ? `/${current.pathname.slice(basePath.length)}`
    : current.pathname
  const redirect = encodeURIComponent(routePath + current.search)
  window.location.href = `${loginPath}?redirect=${redirect}`
}

const refreshPermissionsAfterDenial = (url?: string): void => {
  if (typeof window !== 'undefined' && !url?.startsWith('/api/auth/')) {
    window.dispatchEvent(new Event('yicore:permissions-changed'))
  }
}

axiosInstance.interceptors.response.use(
  (response: AxiosResponse<unknown>) => {
    if (response.config.responseType === 'blob' || response.config.responseType === 'arraybuffer') {
      return response
    }

    const body = parseBaseResponse(response.data)
    const code = body.code
    const msg = body.msg || '请求失败'

    if (code === 200) return response

    if (code === 401) {
      handleSessionExpired(msg)
      return Promise.reject(new UnauthorizedError(msg))
    }

    if (code === 403) refreshPermissionsAfterDenial(response.config.url)
    ElMessage.error(msg)
    return Promise.reject(new ApiError(code, msg, body.data))
  },
  (error) => {
    if (axios.isCancel(error)) return Promise.reject(error)
    const httpStatus = error.response?.status
    const msg =
      error.response?.data?.msg ||
      error.message ||
      '网络异常'

    if (httpStatus === 401) {
      handleSessionExpired(msg)
      return Promise.reject(new UnauthorizedError(msg))
    }
    if (httpStatus === 403) refreshPermissionsAfterDenial(error.config?.url)
    ElMessage.error(msg)
    return Promise.reject(error)
  }
)

export const unwrapResponseData = (value: unknown): unknown => parseBaseResponse(value).data

async function request<T = unknown>(config: RequestConfig): Promise<T> {
  const res = await axiosInstance.request<unknown>(config)
  if (config.responseType === 'blob' || config.responseType === 'arraybuffer') {
    return res.data as T
  }
  return unwrapResponseData(res.data) as T
}

const api = {
  get<T = unknown>(config: RequestConfig) {
    return request<T>({ ...config, method: 'GET' })
  },
  post<T = unknown>(config: RequestConfig) {
    return request<T>({ ...config, method: 'POST' })
  },
  put<T = unknown>(config: RequestConfig) {
    return request<T>({ ...config, method: 'PUT' })
  },
  del<T = unknown>(config: RequestConfig) {
    return request<T>({ ...config, method: 'DELETE' })
  }
}

export default api
