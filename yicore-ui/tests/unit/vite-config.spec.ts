/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'

import { describe, expect, it } from 'vitest'

const viteConfig = readFileSync(resolve(process.cwd(), 'vite.config.ts'), 'utf8')

describe('vite production console policy', () => {
  it('strips debug output while preserving warning and error diagnostics', () => {
    const pure = viteConfig.match(/pure_funcs:\s*\[([^\]]*)\]/)
    expect(pure).not.toBeNull()
    const funcs = (pure?.[1] ?? '').split(',').map(item => item.trim().replace(/^['"]|['"]$/g, ''))
    expect(funcs).toEqual(['console.log', 'console.debug', 'console.info'])
    expect(viteConfig).not.toMatch(/^\s*drop_console:\s*true/m)
    expect(viteConfig).toContain('drop_debugger: true')
  })
})
