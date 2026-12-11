/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import request from '@/utils/http'
import type { FieldSchema } from '@/types/engine/field-schema'
import type { FlowBinding } from '@/types/engine/business-flow'
import type { BusinessFlowDocument, FlowDraft, FlowSummary, FlowValidation, FlowVersion, FlowPreview } from '@/types/engine/business-flow'
const base = '/api/engine/flows'
export const fetchFlows = (params: { keyword?: string; current?: number }) => request.get<{ list: FlowSummary[]; total: number }>({ url: base, params })
export const fetchFlow = (id: string) => request.get<FlowDraft>({ url: `${base}/${id}` })
export const createFlow = (name: string, document: BusinessFlowDocument) => request.post<string>({ url: base, data: { name, document } })
export const saveFlow = (id: string, name: string, revision: number, document: BusinessFlowDocument) => request.put<number>({ url: `${base}/${id}`, data: { name, revision, document } })
export const validateFlow = (id: string, revision: number) => request.post<FlowValidation>({ url: `${base}/${id}/validate`, data: { revision }, timeout: 120_000 })
export const publishFlow = (id: string, validation: FlowValidation) => request.post<void>({ url: `${base}/${id}/publish`, data: { revision: validation.revision, version: validation.version, documentHash: validation.documentHash, compiledHash: validation.compiledHash }, timeout: 120_000 })
export const fetchFlowVersions = (id: string) => request.get<FlowVersion[]>({ url: `${base}/${id}/versions` })
export const fetchPublishedFlowContract = (id: string, signal?: AbortSignal) => request.get<{ version: number; inputSchema: FieldSchema; outputSchema: FieldSchema }>({ url: `${base}/${id}/published-contract`, signal })
export const restoreFlow = (id: string, version: number, revision: number) => request.post<number>({ url: `${base}/${id}/versions/${version}/restore`, data: { revision } })
export const previewFlow = (id: string, revision: number, documentHash: string, input: Record<string, unknown>, mocks: Record<string, Record<string, unknown>>) => request.post<FlowPreview>({ url: `${base}/${id}/preview`, data: { revision, documentHash, input, mocks }, timeout: 30_000 })
export interface ExtractionRequest { revision: number; documentHash: string; nodeIds: string[]; inputNames: Record<string, string>; outputNames: Record<string, string>; code: string; name: string; description: string; category: string }
export interface ExtractionField { key: string; name: string; label: string; schema: FieldSchema; required: boolean; source: FlowBinding }
export interface ExtractionView { inputs: ExtractionField[]; outputs: ExtractionField[]; nodeCount: number }
export interface ExtractionResult { componentId: string; version: number; revision: number; callNodeId: string }
export const checkExtraction = (id: string, data: ExtractionRequest) => request.post<ExtractionView>({ url: `${base}/${id}/extraction/check`, data, timeout: 60_000 })
export const extractFlowComponent = (id: string, data: ExtractionRequest) => request.post<ExtractionResult>({ url: `${base}/${id}/extraction`, data, timeout: 120_000 })
export interface FlowTestCase { id: string; name: string; revision: number }
export interface FlowTestReport { success: boolean; cases: { id: string; name: string; success: boolean; message: string }[] }
export interface FlowVersionDiff {
  baseVersion: number; targetVersion: number; inputContractChanged: boolean; outputContractChanged: boolean; limitsChanged: boolean
  nodeChanges: { id: string; change: 'ADDED' | 'REMOVED' | 'UPDATED'; beforeKind: string | null; afterKind: string | null; changedParts: string[] }[]
  edgeChanges: { id: string; change: 'ADDED' | 'REMOVED' | 'UPDATED' }[]
  inputFieldChanges: ContractFieldChange[]; outputFieldChanges: ContractFieldChange[]
}
export interface ContractFieldChange {
  path: string; change: 'ADDED' | 'REMOVED' | 'UPDATED'; beforeType: string | null; afterType: string | null
  beforeRequired: boolean; afterRequired: boolean; beforeSensitive: boolean; afterSensitive: boolean
}
export interface FlowVersionComparison {
  baselineVersion: number; candidateVersion: number; caseCount: number; behaviorChangedCount: number; complete: boolean
  cases: { id: string; name: string; baselineMatchesExpected: boolean | null; candidateMatchesExpected: boolean | null; behaviorChanged: boolean | null; status: 'COMPARED' | 'TIMED_OUT' | 'NOT_RUN' }[]
}
export interface FlowShadowReport {
  candidateVersion: number; environmentCode: 'development' | 'test' | 'production'
  scannedCount: number; comparedCount: number; behaviorChangedCount: number; complete: boolean
  cases: { sourceVersion: string; startedAt: string; status: 'COMPARED' | 'CANDIDATE_FAILED' | 'TRACE_DATA_UNAVAILABLE' | 'RECORDED_OUTPUT_UNAVAILABLE' | 'SENSITIVE_INPUT_REQUIRED' | 'SENSITIVE_OUTPUT_REQUIRED' | 'NOT_RUN'; sensitiveFieldsOmitted: number; behaviorChanged: boolean | null }[]
}
export const fetchFlowTestCases = (id: string) => request.get<FlowTestCase[]>({ url: `${base}/${id}/test-cases` })
export const saveFlowTestCase = (id: string, name: string, sample: { revision: number; documentHash: string; input: Record<string, unknown>; mocks: Record<string, Record<string, unknown>> }, expected: Record<string, unknown>) => request.post<string>({ url: `${base}/${id}/test-cases`, data: { name, sample, expected }, timeout: 30_000 })
export const deleteFlowTestCase = (id: string, row: FlowTestCase) => request.del<void>({ url: `${base}/${id}/test-cases/${row.id}`, params: { revision: row.revision } })
export const runFlowTestCases = (draft: FlowDraft) => request.post<FlowTestReport>({ url: `${base}/${draft.id}/test-cases/run`, data: { revision: draft.revision, documentHash: draft.documentHash }, timeout: 60_000 })
export const diffFlowVersions = (id: string, baseVersion: number, targetVersion: number) => request.get<FlowVersionDiff>({ url: `${base}/${id}/versions/${baseVersion}/diff/${targetVersion}` })
export const compareFlowVersions = (id: string, baselineVersion: number, candidateVersion: number) => request.post<FlowVersionComparison>({ url: `${base}/${id}/test-cases/compare-versions`, data: { baselineVersion, candidateVersion }, timeout: 60_000 })
export const shadowRunFlowVersion = (id: string, candidateVersion: number, environmentCode: FlowShadowReport['environmentCode']) => request.post<FlowShadowReport>({ url: `${base}/${id}/test-cases/shadow-run`, data: { candidateVersion, environmentCode }, timeout: 60_000 })
export interface FlowDeployment { code: string; name: string; sequence: number; version: number | null; hash: string | null; packageHash: string | null; revision: number }
export interface FlowDeploymentHistory { id: string; environmentCode: string; version: number; compiledHash: string; packageHash: string; previousVersion: number | null; deployedBy: string; deployedAt: string }
export interface FlowReleasePackage { packageHash: string; flowVersion: number; compiledHash: string; dependencyHash: string; dependencies: Record<string, string>[] }
export const fetchFlowDeployments = (id: string) => request.get<FlowDeployment[]>({ url: `${base}/${id}/deployments` })
export const fetchFlowDeploymentHistory = (id: string, environment: string) => request.get<FlowDeploymentHistory[]>({ url: `${base}/${id}/deployments/history`, params: { environment } })
export const fetchFlowReleasePackage = (id: string, hash: string) => request.get<FlowReleasePackage>({ url: `${base}/${id}/release-packages/${hash}` })
export const promoteFlowDeployment = (id: string, data: { sourceEnvironment: string; targetEnvironment: string; packageHash: string; expectedTargetRevision: number }) => request.post<void>({ url: `${base}/${id}/deployments/promote`, data })
export const rollbackFlowDeployment = (id: string, data: { environmentCode: string; historyId: string; expectedTargetRevision: number }) => request.post<void>({ url: `${base}/${id}/deployments/rollback`, data })
