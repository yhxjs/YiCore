/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import type { FormRules } from 'element-plus'

import type {
  InteractionConsumerRequest,
  InteractionConsumerView,
  InteractionCryptoSuite,
  InteractionDemoLanguage,
  InteractionKeySource,
  InteractionKeyStatusView
} from '@/api/engine/interaction-config'
import type { TableColumn } from '@/types/common/ui'

export const CONSUMER_PUBLIC_KEY_MAX_BYTES = 64 * 1024

export const demoLanguages: Array<{ value: InteractionDemoLanguage; label: string }> = [
  { value: 'java', label: 'Java' },
  { value: 'python', label: 'Python' },
  { value: 'node', label: 'Node.js' },
  { value: 'go', label: 'Go' }
]

export const demoBlockedReason = (row: InteractionConsumerView): string =>
  row.ownKeySource === 'MISSING' ? '请先配置我方密钥后再下载 Demo' : ''

const formatDate = (value: unknown): string => {
  if (!value) return '-'
  const date = new Date(String(value))
  return Number.isNaN(date.getTime())
    ? String(value)
    : date.toLocaleString('zh-CN', { hour12: false })
}

export const consumerColumns: TableColumn[] = [
  { prop: 'identity', label: '使用方', minWidth: 190, useSlot: true, mobileRole: 'title' },
  { prop: 'cryptoSuite', label: '算法套件', width: 112, align: 'center', useSlot: true, mobileRole: 'badge' },
  { prop: 'callbackOrigin', label: '回调域名', minWidth: 210, useSlot: true, mobileRole: 'summary' },
  { prop: 'ownKeySource', label: '我方密钥', width: 132, align: 'center', useSlot: true, mobileRole: 'badge' },
  { prop: 'enable', label: '状态', width: 82, align: 'center', useSlot: true, mobileRole: 'badge' },
  { prop: 'updateTime', label: '更新时间', width: 168, formatter: row => formatDate((row as InteractionConsumerView).updateTime) },
  { prop: 'operation', label: '操作', width: 280, fixed: 'right', align: 'center', useSlot: true, mobileRole: 'operation' }
]

export const globalKeyColumns: TableColumn[] = [
  { prop: 'cryptoSuite', label: '算法套件', minWidth: 210, useSlot: true, mobileRole: 'title' },
  { prop: 'configured', label: '配置状态', width: 120, align: 'center', useSlot: true, mobileRole: 'badge' },
  { prop: 'keyFingerprint', label: '公钥指纹', minWidth: 260, useSlot: true, mobileRole: 'summary' },
  { prop: 'updateTime', label: '更新时间', width: 168, formatter: row => formatDate((row as InteractionKeyStatusView).updateTime) },
  { prop: 'operation', label: '操作', width: 290, fixed: 'right', align: 'center', useSlot: true, mobileRole: 'operation' }
]

const validateOrigin = (_rule: unknown, value: string, callback: (error?: Error) => void): void => {
  try {
    const origin = new URL(value)
    const valid = origin.protocol === 'https:'
      && origin.username === ''
      && origin.password === ''
      && origin.pathname === '/'
      && origin.search === ''
      && origin.hash === ''
    callback(valid ? undefined : new Error('请输入不包含路径的 HTTPS 域名'))
  } catch {
    callback(new Error('请输入合法的 HTTPS 域名'))
  }
}

export const consumerRules: FormRules<InteractionConsumerRequest> = {
  consumerCode: [
    { required: true, message: '请输入使用方编码', trigger: 'blur' },
    { pattern: /^[A-Za-z0-9][A-Za-z0-9._-]{1,63}$/, message: '编码长度为 2–64 位，仅允许字母、数字、点、下划线和短横线', trigger: 'blur' }
  ],
  consumerName: [{ required: true, message: '请输入使用方名称', trigger: 'blur' }],
  cryptoSuite: [{ required: true, message: '请选择算法套件', trigger: 'change' }],
  callbackOrigin: [
    { required: true, message: '请输入回调域名', trigger: 'blur' },
    { validator: validateOrigin, trigger: 'blur' }
  ],
  consumerPublicKey: [{ required: true, message: '请输入使用方公钥', trigger: 'blur' }]
}

export const suiteLabel = (suite?: InteractionCryptoSuite): string =>
  suite === 'SM2_SM4' ? 'SM2 / SM4' : 'RSA / AES'

export const suiteDescription = (suite?: InteractionCryptoSuite): string =>
  suite === 'SM2_SM4' ? 'SM2 签名与密钥封装，SM4 对称加密' : 'RSA 签名与密钥封装，AES 对称加密'

export const suiteTagType = (suite?: InteractionCryptoSuite): 'warning' | 'primary' =>
  suite === 'SM2_SM4' ? 'warning' : 'primary'

export const keySourceLabel = (source?: InteractionKeySource): string => {
  if (source === 'CONSUMER') return '使用专属密钥'
  if (source === 'GLOBAL') return '使用全局密钥'
  return '缺少可用密钥'
}

export const shortFingerprint = (value?: string): string => {
  if (!value) return '-'
  return value.length > 30 ? `${value.slice(0, 14)}…${value.slice(-12)}` : value
}
