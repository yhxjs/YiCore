/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import type { FieldSchema } from './field-schema'
import type { ExecutionLimits } from './execution-limits'
export type FlowNodeKind = 'START' | 'END' | 'MAP' | 'COMPONENT' | 'DATA' | 'IF' | 'JUMP' | 'COLLECTION' | 'ATOMIC' | 'SCRIPT' | 'FOR' | 'WHILE' | 'ITERATOR' | 'SWITCH' | 'BREAK' | 'HALT'
export type FlowTransformFunction = 'TRIM' | 'UPPER' | 'LOWER' | 'EMPTY_TO_NULL' | 'NULL_DEFAULT' | 'TO_STRING' | 'TO_NUMBER' | 'TO_INTEGER' | 'TO_BOOLEAN' | 'DECIMAL_TEXT' | 'DATE_ISO' | 'DATETIME_UTC' | 'ROUND' | 'MATCHES' | 'JSON_GET' | 'ADD' | 'SUBTRACT' | 'MULTIPLY' | 'DIVIDE' | 'MODULO'
export interface FlowTransform { function: FlowTransformFunction; version: 1; value?: unknown; format?: string; digits?: number; pattern?: string; path?: string; schema?: FieldSchema; operand?: FlowBinding }
export interface FlowBinding { kind: 'CONSTANT' | 'INPUT' | 'NODE' | 'ITEM' | 'INDEX' | 'OBJECT'; value?: unknown; nodeId?: string; path?: string[]; hasDefault?: boolean; defaultValue?: unknown; steps?: FlowTransform[]; fields?: Record<string, FlowBinding> }
export interface FlowCondition { logic: 'RULE' | 'AND' | 'OR' | 'NOT'; left?: FlowBinding; operator?: string; right?: FlowBinding; children?: FlowCondition[] }
export interface BusinessFlowNode {
  id: string; name: string; kind: FlowNodeKind; x: number; y: number; componentCode?: string; componentVersion?: number
  inputs: Record<string, FlowBinding>; outputSchema?: FieldSchema; condition?: FlowCondition
  operationCode?: string; operationVersion?: number
  capability?: string; config?: Record<string, unknown>; inputSchema?: FieldSchema
  loop?: { times?: FlowBinding; source?: FlowBinding; maxIterations: number; body: BusinessFlowDocument }
  script?: { code: string; version: string; language: string }
  selector?: FlowBinding; cases?: string[]; haltStatus?: 'SUCCESS' | 'FAILED'
  collection?: { source?: FlowBinding; maxItems: number; failurePolicy: 'FAIL' | 'SKIP' | 'COLLECT'; distinctPaths?: string[][] }
}
export interface BusinessFlowEdge { id: string; source: string; target: string; port?: string }
export interface BusinessFlowDocument { documentVersion: '2.0'; inputSchema: FieldSchema; outputSchema: FieldSchema; nodes: BusinessFlowNode[]; edges: BusinessFlowEdge[]; limits?: ExecutionLimits }
export interface FlowDiagnostic { code: string; nodeId: string | null; field: string | null; message: string }
export interface FlowValidation { revision: number; documentHash: string; version: number | null; compiledHash: string | null; success: boolean; diagnostics: FlowDiagnostic[] }
export interface FlowSummary { id: string; code: string; name: string; revision: number; publishedVersion: number | null; permissions: string[] }
export interface FlowDraft extends FlowSummary { documentHash: string; document: BusinessFlowDocument; diagnostics: FlowDiagnostic[]; validation: FlowValidation | null }
export interface FlowVersion { version: number; name: string; draftRevision: number; documentHash: string; compilerVersion: string; compiledHash: string }
export interface FlowPreview { executionId: string; success: boolean; durationMs: number; output: unknown; diagnostics: FlowDiagnostic[]; nodeStates: Record<string, 'SUCCEEDED' | 'FAILED'> }
