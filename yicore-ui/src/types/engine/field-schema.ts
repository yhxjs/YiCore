/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
export type FieldType = 'object' | 'array' | 'string' | 'integer' | 'number' | 'boolean'
export interface FieldSchema {
  type: FieldType | [FieldType, 'null'] | ['null', FieldType]
  title?: string
  description?: string
  properties?: Record<string, FieldSchema>
  required?: string[]
  items?: FieldSchema
  default?: unknown
  enum?: unknown[]
  format?: 'date' | 'date-time' | 'decimal'
  minimum?: number
  maximum?: number
  minLength?: number
  maxLength?: number
  minItems?: number
  maxItems?: number
  additionalProperties?: false
  'x-sensitive'?: boolean
}
export interface FieldViolation { path: string; code: string }
export const fieldType = (schema: FieldSchema): FieldType => Array.isArray(schema.type)
  ? schema.type.find((value): value is FieldType => value !== 'null')! : schema.type
export const nullableField = (schema: FieldSchema) => Array.isArray(schema.type)
export const typeLabels: Record<FieldType, string> = { object: '对象', array: '列表', string: '文本', integer: '整数', number: '数值', boolean: '布尔' }
export const emptyObjectSchema = (): FieldSchema => ({ type: 'object', properties: {}, additionalProperties: false })
export function seedValue(schema: FieldSchema): unknown {
  if (Object.hasOwn(schema, 'default')) return JSON.parse(JSON.stringify(schema.default)) as unknown
  switch (fieldType(schema)) {
    case 'object': return {}
    case 'array': return []
    case 'boolean': return false
    case 'integer': case 'number': return 0
    default: return ''
  }
}

/** Mirrors the server's supported subset; publication and execution still validate on the server. */
export function validateFields(schema: FieldSchema, value: unknown, projection = false): { value: unknown; errors: FieldViolation[] } {
  const errors: FieldViolation[] = []
  const error = (path: string, code: string) => { if (errors.length < 100) errors.push({ path, code }) }
  const equal = (a: unknown, b: unknown): boolean => {
    if (a === b) return true
    if (Array.isArray(a) && Array.isArray(b)) return a.length === b.length && a.every((v, i) => equal(v, b[i]))
    if (isObject(a) && isObject(b)) return Object.keys(a).length === Object.keys(b).length && Object.keys(a).every(k => Object.hasOwn(b, k) && equal(a[k], b[k]))
    return false
  }
  function visit(def: FieldSchema, input: unknown, path: string): unknown {
    if (input === null) {
      if (!nullableField(def)) error(path, 'NULL')
      else if (def.enum && !def.enum.includes(null)) error(path, 'ENUM')
      return null
    }
    const type = fieldType(def)
    const matches = type === 'object' ? isObject(input) : type === 'array' ? Array.isArray(input)
      : type === 'integer' ? typeof input === 'number' && Number.isInteger(input)
        : type === 'number' ? typeof input === 'number' && Number.isFinite(input) : typeof input === type
    if (!matches) { error(path, 'TYPE'); return null }
    let result = input
    const range = (n: number, min?: number, max?: number) => { if (min !== undefined && n < min || max !== undefined && n > max) error(path, 'RANGE') }
    if (isObject(input)) {
      const normalized: Record<string, unknown> = {}
      if (!projection) Object.keys(input).forEach(k => { if (!Object.hasOwn(def.properties || {}, k)) error(path, 'UNKNOWN_FIELD') })
      Object.entries(def.properties || {}).forEach(([name, child]) => {
        const next = `${path}/${name.replace(/~/g, '~0').replace(/\//g, '~1')}`
        if (Object.hasOwn(input, name)) normalized[name] = visit(child, input[name], next)
        else if (Object.hasOwn(child, 'default')) normalized[name] = visit(child, child.default, next)
        else if (def.required?.includes(name)) error(next, 'REQUIRED')
      })
      result = normalized
    } else if (Array.isArray(input)) {
      range(input.length, def.minItems, def.maxItems)
      result = input.map((v, i) => visit(def.items!, v, `${path}/${i}`))
    } else if (typeof input === 'number') {
      range(input, def.minimum, def.maximum)
      if (Number.isInteger(input) && !Number.isSafeInteger(input)) error(path, 'PRECISION')
    } else if (typeof input === 'string') {
      range([...input].length, def.minLength, def.maxLength)
      if (def.format === 'decimal' && !/^[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?$/.test(input)) error(path, 'FORMAT')
      if (def.format === 'date' || def.format === 'date-time') {
        const date = input.slice(0, 10)
        const validDate = /^\d{4}-\d{2}-\d{2}$/.test(date) && Number.isFinite(Date.parse(date)) && new Date(date).toISOString().slice(0, 10) === date
        const validTime = def.format !== 'date-time' || /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2}(\.\d{1,9})?)?(Z|[+-]\d{2}:\d{2})$/.test(input) && Number.isFinite(Date.parse(input))
        if (!validDate || !validTime || def.format === 'date' && input.length !== 10) error(path, 'FORMAT')
      }
    }
    if (def.enum && !def.enum.some(option => equal(option, result))) error(path, 'ENUM')
    return result
  }
  return { value: visit(schema, value, '$'), errors }
}
export function isObject(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === 'object' && !Array.isArray(value)
}
export function redactFields(schema: FieldSchema, value: unknown): unknown {
  if (schema['x-sensitive']) return '••••••'
  if (isObject(value)) return Object.fromEntries(Object.entries(schema.properties || {})
    .filter(([key]) => Object.hasOwn(value, key)).map(([key, field]) => [key, redactFields(field, value[key])]))
  if (Array.isArray(value) && schema.items) return value.map(item => redactFields(schema.items!, item))
  return value
}
export const fieldErrorText: Record<string, string> = { REQUIRED: '请填写必填字段', NULL: '此字段不能设为空值', TYPE: '字段类型不匹配', UNKNOWN_FIELD: '含未声明字段', ENUM: '请选择允许的值', RANGE: '超出允许范围', FORMAT: '格式无效', PRECISION: '数值超出浏览器精确范围，请使用小数文本契约' }
