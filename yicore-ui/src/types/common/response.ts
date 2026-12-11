/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
export interface BaseResponse<T = unknown> {
  code: number
  msg?: string
  data: T
}

const isRecord = (value: unknown): value is Record<string, unknown> => {
  return value != null && typeof value === 'object' && !Array.isArray(value)
}

export function parseResponseRecord(
  value: unknown,
  label = 'response record'
): Record<string, unknown> {
  if (!isRecord(value)) throw new TypeError(`Invalid ${label}`)
  return value
}

const isOptionalString = (value: unknown): value is string | undefined => {
  return value === undefined || typeof value === 'string'
}

/** 已收到响应，但缺少可确认执行结果的有效协议数据。 */
export class ResponseProtocolError extends TypeError {
  constructor(message: string) {
    super(message)
    this.name = 'ResponseProtocolError'
  }
}

export function parseBaseResponse(value: unknown): BaseResponse<unknown> {
  if (!isRecord(value)
      || typeof value.code !== 'number'
      || !Number.isFinite(value.code)
      || !Object.prototype.hasOwnProperty.call(value, 'data')
      || !isOptionalString(value.msg)
      || Object.prototype.hasOwnProperty.call(value, 'message')) {
    throw new ResponseProtocolError('Invalid API response envelope')
  }

  return {
    code: value.code,
    data: value.data,
    ...(value.msg === undefined ? {} : { msg: value.msg })
  }
}

export interface PageResult<T = unknown> {
  list: T[]
  total: number
  current: number
  size: number
  pages: number
}

const paginationFields = ['current', 'size', 'pages'] as const

export function parsePageResult<T>(
  value: unknown,
  parseItem: (item: unknown, index: number) => T
): PageResult<T> {
  if (!isRecord(value)
      || !Array.isArray(value.list)
      || typeof value.total !== 'number'
      || !Number.isFinite(value.total)) {
    throw new TypeError('Invalid page result')
  }

  for (const field of paginationFields) {
    const fieldValue = value[field]
    if (typeof fieldValue !== 'number' || !Number.isFinite(fieldValue)) {
      throw new TypeError('Invalid page result')
    }
  }

  return {
    list: value.list.map(parseItem),
    total: value.total,
    current: value.current as number,
    size: value.size as number,
    pages: value.pages as number
  }
}
