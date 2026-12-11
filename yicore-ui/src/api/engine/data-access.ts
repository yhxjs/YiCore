/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import request from '@/utils/http'
import type { FieldSchema } from '@/types/engine/field-schema'
export type ConnectorType = 'HTTP' | 'MYSQL' | 'STATIC'
export interface ConnectionRequest { name: string; type: ConnectorType; environment: string; config: Record<string, unknown>; revision?: number; enabled: boolean }
export interface Connection extends ConnectionRequest { id: string; revision: number; hasCredentials: boolean; permissions: string[] }
export interface EnvironmentConnectionMapping { environmentCode: 'development' | 'test' | 'production'; sourceConnectionId: string; targetConnectionId: string }
export interface EnvironmentConnectionTarget { id: string; name: string; type: ConnectorType; enabled: boolean }
export interface OperationRequest { code: string; name: string; description: string; type: ConnectorType; connectionId?: string; definition: Record<string, unknown>; inputSchema: FieldSchema; outputSchema: FieldSchema; revision?: number }
export interface OperationDraft { id: string; draft: OperationRequest; revision: number; publishedVersion: number | null; permissions: string[] }
export interface OperationContract { id: string; code: string; name: string; description: string; type: ConnectorType; version: number; definitionHash: string; inputSchema: FieldSchema; outputSchema: FieldSchema; permissions: string[] }
export interface DataPreview { success: boolean; output: unknown; inferredSchema: FieldSchema; durationMs: number; connectionRevision: number | null; message: string }
export interface Page<T> { list: T[]; current: number; size: number; total: number }
const connections = '/api/engine/connections', operations = '/api/engine/data-operations'
export const fetchConnections = (params: { keyword?: string; current?: number }, signal?: AbortSignal) => request.get<Page<Connection>>({ url: connections, params, signal })
export const fetchConnection = (id: string, signal?: AbortSignal) => request.get<Connection>({ url: `${connections}/${id}`, signal })
export const saveConnection = (id: string | undefined, data: ConnectionRequest) => id ? request.put<string>({ url: `${connections}/${id}`, data }) : request.post<string>({ url: connections, data })
export const testConnection = (id: string) => request.post<boolean>({ url: `${connections}/${id}/test`, timeout: 15_000 })
export const fetchEnvironmentConnectionMappings = (id: string) => request.get<EnvironmentConnectionMapping[]>({ url: `${connections}/${id}/environment-mappings` })
export const fetchEnvironmentConnectionTargets = (id: string) => request.get<EnvironmentConnectionTarget[]>({ url: `${connections}/${id}/environment-targets` })
export const saveEnvironmentConnectionMapping = (id: string, data: EnvironmentConnectionMapping) => request.put<void>({ url: `${connections}/${id}/environment-mappings`, data })
export const deleteEnvironmentConnectionMapping = (id: string, environment: EnvironmentConnectionMapping['environmentCode']) => request.del<void>({ url: `${connections}/${id}/environment-mappings/${environment}` })
export const fetchOperations = (params: { keyword?: string; current?: number }) => request.get<Page<OperationContract>>({ url: operations, params })
export const fetchOperationDrafts = (params: { keyword?: string; current?: number }) => request.get<Page<OperationDraft>>({ url: `${operations}/authoring`, params })
export const fetchOperationDraft = (id: string, signal?: AbortSignal) => request.get<OperationDraft>({ url: `${operations}/${id}/authoring`, signal })
export const saveOperation = (id: string | undefined, data: OperationRequest) => id ? request.put<string>({ url: `${operations}/${id}`, data }) : request.post<string>({ url: operations, data })
export const publishOperation = (id: string, revision: number) => request.post<OperationContract>({ url: `${operations}/${id}/publish`, data: { revision } })
export const previewOperation = (id: string, input: Record<string, unknown>, live: boolean, sample: unknown) => request.post<DataPreview>({ url: `${operations}/${id}/preview`, data: { input, live, sample }, timeout: 15_000 })
export const fetchOperationContract = (code: string, version: number, signal?: AbortSignal) => request.get<OperationContract>({ url: `${operations}/contracts/${encodeURIComponent(code)}/${version}`, signal })
export const fetchOperationVersions = (id: string, signal?: AbortSignal) => request.get<OperationContract[]>({ url: `${operations}/${id}/versions`, signal })
export const deleteOperation = (id: string, revision: number) => request.del<void>({ url: `${operations}/${id}`, params: { revision } })
