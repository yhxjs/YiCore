/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import request from '@/utils/http'

export interface YcActionParamVO {
  name?: string
  label?: string
  type?: string
  required?: boolean
  enumOptions?: string[]
  defaultValue?: string
  desc?: string
}

export interface YcActionMethodVO {
  code?: string
  name?: string
  desc?: string
  params?: YcActionParamVO[]
}

export interface YcActionSubjectVO {
  code?: string
  name?: string
  type?: string
  icon?: string
  desc?: string
  actions?: YcActionMethodVO[]
}

/** 已授权业务应用注册的网关与动作。 */
export function fetchActionSubjects() {
  return request.get<YcActionSubjectVO[]>({
    url: '/api/engine/action/subjects'
  })
}
