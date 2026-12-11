/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import assert from 'node:assert/strict'
import { mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { spawnSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'
import { test } from 'node:test'

const checker = fileURLToPath(new URL('./check-type-safety.mjs', import.meta.url))

function runFixture(t, files) {
  const root = mkdtempSync(join(tmpdir(), 'yicore-type-policy-'))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  for (const [name, content] of Object.entries(files)) {
    const path = join(root, name)
    mkdirSync(join(path, '..'), { recursive: true })
    writeFileSync(path, content)
  }
  return spawnSync(process.execPath, [checker, root], { encoding: 'utf8' })
}

test('accepts safe nested sources and preserves declaration/extension exclusions', t => {
  const result = runFixture(t, {
    'nested/safe.ts': 'const value: unknown = {}\n',
    'safe.vue': '<script setup lang="ts">const label = "many"</script>',
    'external.d.ts': 'declare const value: any',
    'external.js': 'const value = {} as any'
  })
  assert.equal(result.status, 0, result.stderr)
})

for (const escape of ['value as any', 'const value: any = {}', 'Array<any>', 'value as unknown as string']) {
  test(`rejects ${escape} with file and line evidence`, t => {
    const result = runFixture(t, { 'nested/unsafe.vue': `safe\n${escape}\n` })
    assert.equal(result.status, 1, result.stderr)
    assert.match(result.stderr, /unsafe\.vue:2:/)
    assert.ok(result.stderr.includes(escape))
  })
}

test('fails when the source directory cannot be scanned', () => {
  const result = spawnSync(process.execPath, [checker, join(tmpdir(), 'missing-yicore-source', 'src')],
    { encoding: 'utf8' })
  assert.notEqual(result.status, 0)
})
