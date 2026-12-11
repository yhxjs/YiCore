/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { describe, expect, it } from 'vitest'
import SchemaValueInput from '@/components/schema/SchemaValueInput.vue'
import type { FieldSchema } from '@/types/engine/field-schema'

describe('schema field error accessibility', () => {
  it.each([
    [{ type: 'string' }, '', true], [{ type: 'number' }, 2, true],
    [{ type: 'boolean' }, false, true], [{ type: 'boolean' }, false, false],
    [{ type: 'string', enum: ['ok'] }, 'ok', true]
  ] as [FieldSchema, unknown, boolean][])('associates error and help with the actual %j control', async (schema, value, direct) => {
    const wrapper = mount(SchemaValueInput, { props: { schema: { ...schema, description: '字段说明' }, modelValue: value, label: '字段', required: true, direct, errors: [{ path: '$', code: 'REQUIRED' }] }, global: { plugins: [ElementPlus] } })
    const inputs = wrapper.findAll('input')
    expect(inputs.length).toBeGreaterThan(0)
    for (const input of inputs) {
      expect(input.attributes('aria-invalid')).toBe('true')
      expect(input.attributes('aria-required')).toBe('true')
      const ids = input.attributes('aria-describedby')!.split(' ')
      expect(ids).toContain(wrapper.get('.help').attributes('id'))
      expect(ids).toContain(wrapper.get('.field-error').attributes('id'))
    }
    await wrapper.setProps({ errors: [] })
    for (const input of inputs) {
      expect(input.attributes('aria-invalid')).toBe('false')
      expect(input.attributes('aria-describedby')).toBe(wrapper.get('.help').attributes('id'))
    }
    wrapper.unmount()
  })
  it('associates missing-field errors with the mode control and composite group', () => {
    const wrapper = mount(SchemaValueInput, { props: { schema: { type: 'array', items: { type: 'string' } }, modelValue: undefined, label: '列表', required: true, errors: [{ path: '$', code: 'REQUIRED' }] }, global: { plugins: [ElementPlus] } })
    expect(wrapper.get('input[role="combobox"]').attributes('aria-invalid')).toBe('true')
    expect(wrapper.get('[role="group"]').attributes('aria-describedby')).toBe(wrapper.get('.field-error').attributes('id'))
    wrapper.unmount()
  })
})
