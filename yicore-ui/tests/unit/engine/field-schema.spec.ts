/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'
import { validateFields, redactFields, type FieldSchema } from '@/types/engine/field-schema'

interface Example { name: string; schema: FieldSchema; value: unknown; expected?: unknown; mode?: string; error?: string }
const examples: Example[] = JSON.parse(readFileSync(resolve('../yicore-runtime/src/test/resources/contracts/field-schema-v1-cases.json'), 'utf8'))
describe('shared component field contract', () => {
  it.each(examples)('$name', example => {
    const result = validateFields(example.schema, example.value, example.mode === 'output')
    if (example.error) expect(result.errors.map(v => v.code)).toContain(example.error)
    else { expect(result.errors).toEqual([]); expect(result.value).toEqual(example.expected) }
  })
  it('does not silently accept integer precision already lost in JavaScript', () => {
    expect(validateFields({ type: 'integer' }, 9007199254740992).errors).toContainEqual({ path: '$', code: 'PRECISION' })
  })
  it('copies nested defaults separately for each invocation', () => {
    const schema: FieldSchema = { type: 'object', properties: { tags: { type: 'array', items: { type: 'string' }, default: ['a'] } } }
    const first = validateFields(schema, {}).value as { tags: string[] }
    first.tags.push('b')
    expect(validateFields(schema, {}).value).toEqual({ tags: ['a'] })
  })
  it('masks sensitive nested output fields and drops undeclared fields for display', () => {
    const schema: FieldSchema = { type: 'object', properties: { rows: { type: 'array', items: { type: 'object', properties: { name: { type: 'string' }, phone: { type: 'string', 'x-sensitive': true } } } } } }
    expect(redactFields(schema, { rows: [{ name: '张三', phone: 'private', secret: 'hidden' }], internal: 1 })).toEqual({ rows: [{ name: '张三', phone: '••••••' }] })
  })
})
