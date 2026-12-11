/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import request from '@/utils/http'
import { downloadBlob } from '@/utils/file/download'
import { parsePageResult, parseResponseRecord } from '@/types/common/response'

export type InteractionCryptoSuite = 'RSA_AES' | 'SM2_SM4'
export type InteractionScopeType = 'GLOBAL' | 'CONSUMER'
export type InteractionKeySource = 'GLOBAL' | 'CONSUMER' | 'MISSING'
export type InteractionDemoLanguage = 'java' | 'python' | 'node' | 'go'

export interface InteractionConsumerView {
  id: string
  revision: number
  consumerCode: string
  consumerName: string
  cryptoSuite: InteractionCryptoSuite
  callbackOrigin: string
  environmentCode: 'development' | 'test' | 'production'
  consumerPublicKey: string
  consumerKeyFingerprint?: string
  enable: 0 | 1
  ownKeySource: InteractionKeySource
  createTime?: string
  updateTime?: string
  allowedChainCodes: string[]
}

export interface InteractionConsumerRequest {
  revision?: number
  consumerCode: string
  consumerName: string
  cryptoSuite: InteractionCryptoSuite
  callbackOrigin: string
  environmentCode: 'development' | 'test' | 'production'
  consumerPublicKey: string
  enable: 0 | 1
  allowedChainCodes: string[]
}

export interface InteractionConsumerQuery {
  current?: number
  size?: number
  consumerCode?: string
  consumerName?: string
  cryptoSuite?: InteractionCryptoSuite
  enable?: 0 | 1
}

export interface InteractionKeyRequest {
  scopeType: InteractionScopeType
  scopeRef?: string
  cryptoSuite: InteractionCryptoSuite
  publicKeyPem?: string
  privateKeyPem?: string
  expectedKeyVersion?: string
}

export interface InteractionKeyStatusView {
  scopeType: InteractionScopeType
  scopeRef: string
  cryptoSuite: InteractionCryptoSuite
  configured: boolean
  masterKeyConfigured: boolean
  publicKeyPem?: string
  keyFingerprint?: string
  keyVersion?: string
  updateTime?: string
}

export interface InteractionGeneratedKeyView {
  scopeType: InteractionScopeType
  scopeRef: string
  cryptoSuite: InteractionCryptoSuite
  publicKeyPem: string
  privateKeyPem: string
  keyFingerprint: string
  keyVersion: string
}

const BASE_URL = '/api/engine/interaction-config'

const isOptionalString = (value: unknown): value is string | undefined =>
  value === undefined || typeof value === 'string'

const isExternalId = (value: unknown): value is string =>
  typeof value === 'string' && value.length > 0

const isCryptoSuite = (value: unknown): value is InteractionCryptoSuite =>
  value === 'RSA_AES' || value === 'SM2_SM4'

const isKeySource = (value: unknown): value is InteractionKeySource =>
  value === 'GLOBAL' || value === 'CONSUMER' || value === 'MISSING'

const isEnvironmentCode = (value: unknown): value is InteractionConsumerView['environmentCode'] =>
  value === 'development' || value === 'test' || value === 'production'

const parseConsumer = (value: unknown): InteractionConsumerView => {
  const record = parseResponseRecord(value, 'interaction consumer')
  const environmentCode = record.environmentCode === undefined ? 'production' : record.environmentCode
  if (!isExternalId(record.id)
      || typeof record.revision !== 'number'
      || !Number.isInteger(record.revision) || record.revision < 0
      || typeof record.consumerCode !== 'string'
      || typeof record.consumerName !== 'string'
      || !isCryptoSuite(record.cryptoSuite)
      || typeof record.callbackOrigin !== 'string'
      || !isEnvironmentCode(environmentCode)
      || typeof record.consumerPublicKey !== 'string'
      || (record.enable !== 0 && record.enable !== 1)
      || !isKeySource(record.ownKeySource)
      || !isOptionalString(record.consumerKeyFingerprint)
      || !isOptionalString(record.createTime)
      || !isOptionalString(record.updateTime)) {
    throw new TypeError('Invalid interaction consumer')
  }
  if (!Array.isArray(record.allowedChainCodes) || !record.allowedChainCodes.every(code => typeof code === 'string')) throw new TypeError('Invalid consumer flow grants')

  return {
    id: record.id,
    revision: record.revision,
    consumerCode: record.consumerCode,
    consumerName: record.consumerName,
    cryptoSuite: record.cryptoSuite,
    callbackOrigin: record.callbackOrigin,
    environmentCode,
    consumerPublicKey: record.consumerPublicKey,
    enable: record.enable,
    ownKeySource: record.ownKeySource,
    allowedChainCodes: record.allowedChainCodes,
    ...(record.consumerKeyFingerprint === undefined
      ? {}
      : { consumerKeyFingerprint: record.consumerKeyFingerprint }),
    ...(record.createTime === undefined ? {} : { createTime: record.createTime }),
    ...(record.updateTime === undefined ? {} : { updateTime: record.updateTime })
  }
}

export function fetchInteractionFlowChoices(search = '', signal?: AbortSignal) {
  return request.get<Array<{ code: string; name: string }>>({ url: `${BASE_URL}/flow-choices`, params: { search }, signal })
}

const parseKeyStatus = (value: unknown): InteractionKeyStatusView => {
  const record = parseResponseRecord(value, 'interaction key status')
  if ((record.scopeType !== 'GLOBAL' && record.scopeType !== 'CONSUMER')
      || typeof record.scopeRef !== 'string'
      || !isCryptoSuite(record.cryptoSuite)
      || typeof record.configured !== 'boolean'
      || typeof record.masterKeyConfigured !== 'boolean'
      || (record.configured && !isExternalId(record.keyVersion))
      || !isOptionalString(record.keyVersion)
      || !isOptionalString(record.publicKeyPem)
      || !isOptionalString(record.keyFingerprint)
      || !isOptionalString(record.updateTime)) {
    throw new TypeError('Invalid interaction key status')
  }

  return {
    scopeType: record.scopeType,
    scopeRef: record.scopeRef,
    cryptoSuite: record.cryptoSuite,
    configured: record.configured,
    masterKeyConfigured: record.masterKeyConfigured,
    ...(record.publicKeyPem === undefined ? {} : { publicKeyPem: record.publicKeyPem }),
    ...(record.keyFingerprint === undefined ? {} : { keyFingerprint: record.keyFingerprint }),
    ...(record.keyVersion === undefined ? {} : { keyVersion: record.keyVersion }),
    ...(record.updateTime === undefined ? {} : { updateTime: record.updateTime })
  }
}

const parseGeneratedKey = (value: unknown): InteractionGeneratedKeyView => {
  const record = parseResponseRecord(value, 'generated interaction key')
  if ((record.scopeType !== 'GLOBAL' && record.scopeType !== 'CONSUMER')
      || typeof record.scopeRef !== 'string'
      || !isCryptoSuite(record.cryptoSuite)
      || typeof record.publicKeyPem !== 'string'
      || typeof record.privateKeyPem !== 'string'
      || typeof record.keyFingerprint !== 'string'
      || !isExternalId(record.keyVersion)) {
    throw new TypeError('Invalid generated interaction key')
  }

  return {
    scopeType: record.scopeType,
    scopeRef: record.scopeRef,
    cryptoSuite: record.cryptoSuite,
    publicKeyPem: record.publicKeyPem,
    privateKeyPem: record.privateKeyPem,
    keyFingerprint: record.keyFingerprint,
    keyVersion: record.keyVersion
  }
}

const parseKeyStatusList = (value: unknown): InteractionKeyStatusView[] => {
  if (!Array.isArray(value)) throw new TypeError('Invalid interaction key status list')
  return value.map(parseKeyStatus)
}

export async function fetchInteractionConsumers(
  params?: InteractionConsumerQuery,
  signal?: AbortSignal
) {
  const value = await request.get<unknown>({
    url: `${BASE_URL}/consumers`,
    params,
    signal
  })
  return parsePageResult(value, parseConsumer)
}

export async function fetchInteractionConsumer(id: string) {
  const value = await request.get<unknown>({ url: `${BASE_URL}/consumers/${id}` })
  return parseConsumer(value)
}

export async function createInteractionConsumer(data: InteractionConsumerRequest) {
  const value = await request.post<unknown>({ url: `${BASE_URL}/consumers`, data })
  return parseConsumer(value)
}

export async function updateInteractionConsumer(
  id: string,
  data: InteractionConsumerRequest
) {
  const value = await request.put<unknown>({ url: `${BASE_URL}/consumers/${id}`, data })
  return parseConsumer(value)
}

export function setInteractionConsumerEnabled(id: string, enable: 0 | 1, revision: number) {
  return request.put<void>({
    url: `${BASE_URL}/consumers/${id}/enable`,
    params: { enable, revision }
  })
}

export function deleteInteractionConsumer(id: string) {
  return request.del<void>({ url: `${BASE_URL}/consumers/${id}` })
}

export async function fetchGlobalInteractionKeys(signal?: AbortSignal) {
  const value = await request.get<unknown>({ url: `${BASE_URL}/keys/global`, signal })
  return parseKeyStatusList(value)
}

export async function fetchInteractionKeyStatus(params: InteractionKeyRequest) {
  const value = await request.get<unknown>({
    url: `${BASE_URL}/keys/status`,
    params: keyScopeParams(params)
  })
  return parseKeyStatus(value)
}

export async function generateInteractionKey(data: InteractionKeyRequest) {
  const value = await request.post<unknown>({
    url: `${BASE_URL}/keys/generate`,
    data
  })
  return parseGeneratedKey(value)
}

export async function importInteractionKey(data: InteractionKeyRequest) {
  const value = await request.post<unknown>({
    url: `${BASE_URL}/keys/import`,
    data
  })
  return parseGeneratedKey(value)
}

export function deleteInteractionKey(params: InteractionKeyRequest) {
  return request.del<void>({
    url: `${BASE_URL}/keys`,
    params: {
      ...keyScopeParams(params),
      ...(params.expectedKeyVersion === undefined ? {} : { expectedKeyVersion: params.expectedKeyVersion })
    }
  })
}

export async function downloadInteractionDemo(
  consumerId: string,
  language: InteractionDemoLanguage,
  consumerCode: string
) {
  const archive = await request.get<Blob>({
    url: `${BASE_URL}/consumers/${consumerId}/demo/${language}`,
    responseType: 'blob'
  })
  downloadBlob(
    archive,
    `yicore-webhook-${safeFilePart(consumerCode)}-${language}.zip`,
    'application/zip'
  )
}

const keyScopeParams = (requestData: InteractionKeyRequest) => ({
  scopeType: requestData.scopeType,
  cryptoSuite: requestData.cryptoSuite,
  ...(requestData.scopeRef === undefined ? {} : { scopeRef: requestData.scopeRef })
})

const safeFilePart = (value: string) => value.replace(/[^A-Za-z0-9._-]/g, '_') || 'consumer'
