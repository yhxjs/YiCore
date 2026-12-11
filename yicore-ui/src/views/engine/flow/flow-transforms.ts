/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import type { FlowTransform, FlowTransformFunction } from '@/types/engine/business-flow'
import { fieldType, nullableField, type FieldSchema, type FieldType } from '@/types/engine/field-schema'

export const arithmeticFunctions: FlowTransformFunction[] = ['ADD', 'SUBTRACT', 'MULTIPLY', 'DIVIDE', 'MODULO']
export function acceptsTransform(schema: FieldSchema, fn: FlowTransformFunction): boolean {
  const type = fieldType(schema)
  if (fn === 'JSON_GET') return ['string', 'object', 'array'].includes(type)
  if (arithmeticFunctions.includes(fn)) return ['number', 'integer'].includes(type)
  if (['TRIM', 'UPPER', 'LOWER', 'EMPTY_TO_NULL', 'DATE_ISO', 'DATETIME_UTC', 'MATCHES'].includes(fn)) return type === 'string'
  if (['TO_NUMBER', 'TO_INTEGER', 'DECIMAL_TEXT'].includes(fn)) return ['string', 'number', 'integer'].includes(type)
  if (fn === 'ROUND') return ['number', 'integer'].includes(type)
  if (fn === 'TO_BOOLEAN') return ['string', 'boolean'].includes(type)
  if (fn === 'TO_STRING') return ['string', 'number', 'integer', 'boolean'].includes(type)
  return true
}
export function transformedSchema(schema: FieldSchema, steps: FlowTransform[]): FieldSchema {
  for (const step of steps) {
    if (step.function === 'NULL_DEFAULT') { schema = { ...schema, type: fieldType(schema) }; continue }
    if (step.function === 'JSON_GET') {
      let selected: FieldSchema | undefined = schema
      let sensitive = !!schema['x-sensitive']
      for (const part of (step.path || '').split('/').slice(1)) {
        selected = selected && (fieldType(selected) === 'array' ? selected.items : selected.properties?.[part.replace(/~1/g, '/').replace(/~0/g, '~')])
        sensitive ||= !!selected?.['x-sensitive']
      }
      const result = step.schema ?? { type: 'string' }
      schema = { ...result, ...(nullableField(schema) ? { type: [fieldType(result), 'null'] as FieldSchema['type'] } : {}), ...(sensitive || selected && sensitiveSchema(selected) ? { 'x-sensitive': true } : {}) }
      continue
    }
    let type: FieldType = fieldType(schema)
    if (['TO_STRING', 'DECIMAL_TEXT', 'DATE_ISO', 'DATETIME_UTC'].includes(step.function)) type = 'string'
    if (['TO_NUMBER', 'ROUND', ...arithmeticFunctions].includes(step.function)) type = 'number'
    if (step.function === 'TO_INTEGER') type = 'integer'
    if (step.function === 'TO_BOOLEAN') type = 'boolean'
    schema = { type: nullableField(schema) || step.function === 'EMPTY_TO_NULL' ? [type, 'null'] : type,
      ...(schema['x-sensitive'] ? { 'x-sensitive': true } : {}) }
  }
  return schema
}
function sensitiveSchema(schema: FieldSchema): boolean { return !!schema['x-sensitive'] || !!schema.items && sensitiveSchema(schema.items) || Object.values(schema.properties ?? {}).some(sensitiveSchema) }
