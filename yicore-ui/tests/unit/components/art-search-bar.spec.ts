/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { describe, expect, it } from 'vitest'
import ArtSearchBar from '@/components/ArtSearchBar.vue'

describe('ArtSearchBar', () => {
  it('uses one semantic filter surface and preserves reset/search events', async () => {
    const wrapper = mount(ArtSearchBar, {
      props: { modelValue: {}, items: [] },
      global: { plugins: [ElementPlus] }
    })

    expect(wrapper.element.tagName).toBe('SECTION')

    await wrapper.get('.art-search-bar__reset').trigger('click')
    await wrapper.get('.art-search-bar__submit').trigger('click')

    expect(wrapper.emitted('reset')).toHaveLength(1)
    expect(wrapper.emitted('search')).toHaveLength(1)
  })
})
