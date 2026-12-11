/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { isObject, validateFields, type FieldSchema } from './field-schema'

const types = new Set(['object', 'array', 'string', 'integer', 'number', 'boolean'])
const keys = new Set(['type', 'properties', 'required', 'items', 'enum', 'default', 'title', 'description', 'format', 'minimum', 'maximum', 'minLength', 'maxLength', 'minItems', 'maxItems', 'additionalProperties', 'x-sensitive'])

/** Validate the authoring subset before recursive editors or value validators consume it. */
export function requireFieldSchema(value: unknown): asserts value is FieldSchema {
  let count = 0
  function visit(raw: unknown, path: string, depth: number): void {
    const fail = (reason: string): never => { throw new Error(`${path}: ${reason}`) }
    if (!isObject(raw) || depth > 16 || ++count > 512) fail('字段契约结构无效或超过限制')
    const schema = raw as Record<string, unknown>
    if (Object.keys(schema).some(key => !keys.has(key))) fail('不支持的字段契约属性')
    let type = schema.type
    if (Array.isArray(type)) {
      if (type.length !== 2 || !type.includes('null')) fail('可空类型必须包含一个类型和 null')
      type = type.find(item => item !== 'null')
    }
    if (typeof type !== 'string' || !types.has(type)) fail('字段类型无效')
    for (const key of ['title', 'description', 'format']) if (Object.hasOwn(schema, key) && typeof schema[key] !== 'string') fail(`${key} 必须为文本`)
    if (Object.hasOwn(schema, 'x-sensitive') && typeof schema['x-sensitive'] !== 'boolean') fail('敏感标记必须为布尔值')
    if (Object.hasOwn(schema, 'additionalProperties') && (type !== 'object' || schema.additionalProperties !== false)) fail('额外字段仅支持对象类型且必须为 false')
    if (Object.hasOwn(schema, 'properties')) {
      if (type !== 'object' || !isObject(schema.properties)) fail('对象字段定义无效')
      for (const [name, child] of Object.entries(schema.properties as Record<string, unknown>)) {
        if (!name.trim() || ['__proto__', 'prototype', 'constructor'].includes(name)) fail('字段名无效')
        visit(child, `${path}.properties.${name}`, depth + 1)
      }
    }
    if (Object.hasOwn(schema, 'required')) {
      if (type !== 'object' || !Array.isArray(schema.required) || schema.required.some(name => typeof name !== 'string' || !Object.hasOwn(schema.properties || {}, name)) || new Set(schema.required).size !== schema.required.length) fail('必填字段必须唯一且已声明')
    }
    if (type === 'array') visit(schema.items, `${path}.items`, depth + 1)
    else if (Object.hasOwn(schema, 'items')) fail('items 仅适用于数组')
    for (const [lower, upper, allowed, integer] of [['minLength', 'maxLength', 'string', true], ['minItems', 'maxItems', 'array', true], ['minimum', 'maximum', 'number', false]] as const) {
      for (const bound of [lower, upper]) {
        if (!Object.hasOwn(schema, bound)) continue
        const n = schema[bound]
        if (type !== allowed && !(allowed === 'number' && type === 'integer') || typeof n !== 'number' || !Number.isFinite(n) || integer && (!Number.isInteger(n) || n < 0)) fail(`${bound} 无效`)
      }
      if (typeof schema[lower] === 'number' && typeof schema[upper] === 'number' && schema[lower] > schema[upper]) fail('字段上下界倒置')
    }
    if (Object.hasOwn(schema, 'format') && (type !== 'string' || !['date', 'date-time', 'decimal'].includes(String(schema.format)))) fail('格式无效')
    const definition = raw as FieldSchema
    if (Object.hasOwn(schema, 'enum')) {
      if (!Array.isArray(schema.enum) || !schema.enum.length || schema.enum.length > 256) fail('枚举必须包含 1–256 项')
      for (const option of schema.enum as unknown[]) if (validateFields(definition, option).errors.length) fail('枚举值与契约不匹配')
    }
    if (Object.hasOwn(schema, 'default') && validateFields(definition, schema.default).errors.length) fail('默认值与契约不匹配')
  }
  visit(value, '$', 0)
}
