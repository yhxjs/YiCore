/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import request from '@/utils/http'
export interface ComponentVersionState { version: number; status: 'PUBLISHED' | 'RETIRED' | 'REVOKED' }
export const fetchComponentLifecycle = (id: string) => request.get<ComponentVersionState[]>({ url: `/api/engine/business-components/${id}/lifecycle` })
export const changeComponentLifecycle = (id: string, row: ComponentVersionState, status: ComponentVersionState['status'], reason: string) => request.put<void>({ url: `/api/engine/business-components/${id}/lifecycle/${row.version}`, data: { expectedStatus: row.status, status, reason } })
import type { FieldSchema, FieldViolation } from '@/types/engine/field-schema'
import type { BusinessFlowDocument, FlowDiagnostic, FlowValidation, FlowVersion, FlowPreview } from '@/types/engine/business-flow'
import type { FlowVersionComparison, FlowVersionDiff } from './business-flow'
import type { FlowTestCase, FlowTestReport, saveFlowTestCase } from './business-flow'
export interface BusinessComponent {
  id: string; code: string; name: string; description: string; category: string; version: number
  inputSchema: FieldSchema; outputSchema: FieldSchema; permissions: string[]
}
export interface ComponentDraftRequest {
  code: string; name: string; description: string; category: string; document: BusinessFlowDocument; revision?: number
}
export interface ComponentDraft { id: string; revision: number; draft: ComponentDraftRequest; publishedVersion: number | null; permissions: string[]; rules: { revision: number; documentHash: string; validation: FlowValidation | null; diagnostics: FlowDiagnostic[]; publishedVersion: number | null } }
export interface ComponentExecution { executionId: string; success: boolean; durationMs: number; output: Record<string, unknown>; errorCode: string | null; message: string; fields: FieldViolation[] }
interface Page<T> { list: T[]; total: number; current: number; size: number }
const base = '/api/engine/business-components'
export const fetchBusinessComponents = (params: { keyword?: string; current?: number; category?: string }) => request.get<Page<BusinessComponent>>({ url: base, params })
export const fetchBusinessComponentVersions = (id: string) => request.get<BusinessComponent[]>({ url: `${base}/${id}/versions` })
export const fetchComponentVersionReferences = (id: string, version: number) => request.get<{ flowCode: string; flowName: string; flowVersion: number | null; source: 'DRAFT' | 'VERSION' }[]>({ url: `${base}/${id}/versions/${version}/references` })
export const fetchBusinessComponentContract = (code: string, version: number, signal?: AbortSignal) => request.get<BusinessComponent>({ url: `${base}/contracts/${encodeURIComponent(code)}/${version}`, signal })
export const fetchComponentDrafts = (params: { keyword?: string; current?: number; category?: string }) => request.get<Page<ComponentDraft>>({ url: `${base}/authoring`, params })
export const fetchComponentDraft = (id: string) => request.get<ComponentDraft>({ url: `${base}/${id}/authoring` })
export const saveComponentDraft = (id: string | undefined, data: ComponentDraftRequest) => id
  ? request.put<string>({ url: `${base}/${id}`, data }) : request.post<string>({ url: base, data })
export const publishBusinessComponent = (id: string, revision: number, implementationHash: string) => request.post<{ version: number; revision: number }>({ url: `${base}/${id}/publish`, data: { revision, implementationHash }, timeout: 120_000 })
export const executeBusinessComponent = (id: string, version: number, input: Record<string, unknown>) => request.post<ComponentExecution>({ url: `${base}/${id}/versions/${version}/execute`, data: { input }, timeout: 120_000 })
export const validateComponentRules = (id: string, revision: number) => request.post<FlowValidation>({ url: `${base}/${id}/rules/validate`, data: { revision }, timeout: 120_000 })
export const fetchComponentRuleVersions = (id: string) => request.get<FlowVersion[]>({ url: `${base}/${id}/rules/versions` })
export const diffComponentRuleVersions = (id: string, baseVersion: number, targetVersion: number) => request.get<FlowVersionDiff>({ url: `${base}/${id}/rules/versions/${baseVersion}/diff/${targetVersion}` })
export const compareComponentRuleVersions = (id: string, baselineVersion: number, candidateVersion: number) => request.post<FlowVersionComparison>({ url: `${base}/${id}/rules/test-cases/compare-versions`, data: { baselineVersion, candidateVersion }, timeout: 60_000 })
export const restoreComponentRules = (id: string, version: number, revision: number) => request.post<number>({ url: `${base}/${id}/rules/versions/${version}/restore`, data: { revision } })
export const previewComponentRules = (id: string, revision: number, documentHash: string, input: Record<string, unknown>, mocks: Record<string, Record<string, unknown>>) => request.post<FlowPreview>({ url: `${base}/${id}/rules/preview`, data: { revision, documentHash, input, mocks }, timeout: 30_000 })
export const fetchComponentTestCases = (id: string) => request.get<FlowTestCase[]>({ url: `${base}/${id}/rules/test-cases` })
export const saveComponentTestCase = (id: string, name: string, sample: Parameters<typeof saveFlowTestCase>[2], expected: Record<string, unknown>) => request.post<string>({ url: `${base}/${id}/rules/test-cases`, data: { name, sample, expected }, timeout: 30_000 })
export const deleteComponentTestCase = (id: string, row: FlowTestCase) => request.del<void>({ url: `${base}/${id}/rules/test-cases/${row.id}`, params: { revision: row.revision } })
export const runComponentTestCases = (draft: { id: string; revision: number; documentHash: string }) => request.post<FlowTestReport>({ url: `${base}/${draft.id}/rules/test-cases/run`, data: { revision: draft.revision, documentHash: draft.documentHash }, timeout: 60_000 })
