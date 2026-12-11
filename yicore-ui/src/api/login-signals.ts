/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
export const LOGIN_DEVICE_ID_KEY = 'yicore_login_device_id'
export const LOGIN_SESSION_ID_KEY = 'yicore_login_session_id'

/** 登出时清除设备标识，避免共享电脑上形成跨账号持久追踪 ID。 */
export function clearLoginSignals(): void {
  try {
    globalThis.localStorage?.removeItem(LOGIN_DEVICE_ID_KEY)
  } catch {
    // 浏览器可禁用站点存储；各存储区域独立清理。
  }
  try {
    globalThis.sessionStorage?.removeItem(LOGIN_SESSION_ID_KEY)
  } catch {
    // 可选追踪标识清理失败不阻断登出。
  }
}

export interface LoginSignals {
  deviceId?: string
  sessionId?: string
}

const UUID_PATTERN =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

export function getOrCreateLoginId(
  storage: Storage,
  key: string,
  createId: () => string = () => globalThis.crypto.randomUUID()
): string | undefined {
  try {
    const existing = canonicalUuid(storage.getItem(key))
    if (existing) return existing

    const created = canonicalUuid(createId())
    if (!created) return undefined
    storage.setItem(key, created)
    return created
  } catch {
    return undefined
  }
}

export function collectLoginSignals(): LoginSignals {
  let deviceId: string | undefined
  let sessionId: string | undefined
  try {
    deviceId = getOrCreateLoginId(globalThis.localStorage, LOGIN_DEVICE_ID_KEY)
  } catch {
    // Storage can be unavailable in restricted browser contexts.
  }
  try {
    sessionId = getOrCreateLoginId(globalThis.sessionStorage, LOGIN_SESSION_ID_KEY)
  } catch {
    // Each missing signal is independent; address protection remains active.
  }
  return {
    ...(deviceId ? { deviceId } : {}),
    ...(sessionId ? { sessionId } : {})
  }
}

function canonicalUuid(raw: string | null | undefined): string | undefined {
  const value = raw?.trim()
  if (!value || !UUID_PATTERN.test(value)) return undefined
  return value.toLowerCase()
}
