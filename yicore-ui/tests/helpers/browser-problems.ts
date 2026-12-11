/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */

/** 浏览器/依赖已知的非应用错误，不应掩盖真实 pageerror 或业务 console error。 */
export function isExpectedBrowserNoise(message: string): boolean {
  return message.includes('ResizeObserver loop completed with undelivered notifications')
}
