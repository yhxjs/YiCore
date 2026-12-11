/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
/**
 * 登录后回跳路径的统一校验：只允许站内绝对路径，
 * 拒绝协议相对地址（//evil.com）与外部 URL（开放重定向防护）。
 * LoginPage 的登录成功跳转与 retryAuthStatus 必须共用本函数，避免口径漂移。
 */
export function safeRedirectPath(raw: unknown, fallback: string): string {
  if (typeof raw !== 'string' || raw.length === 0) {
    return fallback
  }
  return raw.startsWith('/') && !raw.startsWith('//') ? raw : fallback
}
