/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
/** 只有当前请求可以更新状态；发起新请求或取消会使前一个请求失效。 */
export interface RequestOwner {
  sequence: number
  controller: AbortController | null
}

export const createRequestOwner = (): RequestOwner => ({ sequence: 0, controller: null })

export const beginRequest = (owner: RequestOwner) => {
  owner.controller?.abort()
  const controller = new AbortController()
  owner.sequence += 1
  owner.controller = controller
  return { sequence: owner.sequence, controller }
}

export const ownsRequest = (
  owner: RequestOwner,
  sequence: number,
  controller: AbortController
): boolean => owner.sequence === sequence
  && owner.controller === controller
  && !controller.signal.aborted

export const cancelRequest = (owner: RequestOwner): void => {
  owner.sequence += 1
  owner.controller?.abort()
  owner.controller = null
}

/** finally 中调用：若仍是当前请求则释放槽位，返回是否仍然持有 */
export const settleRequest = (
  owner: RequestOwner,
  sequence: number,
  controller: AbortController
): boolean => {
  if (!ownsRequest(owner, sequence, controller)) return false
  owner.controller = null
  return true
}
