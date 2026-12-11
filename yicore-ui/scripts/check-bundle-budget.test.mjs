/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, mkdir, writeFile, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { randomBytes } from 'node:crypto'
import { spawnSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'

const script = fileURLToPath(new URL('./check-bundle-budget.mjs', import.meta.url))

async function check(t, manifest, files) {
  const root = await mkdtemp(join(tmpdir(), 'yicore-bundle-budget-'))
  t.after(() => rm(root, { recursive: true, force: true }))
  await mkdir(join(root, 'dist/.vite'), { recursive: true })
  await mkdir(join(root, 'dist/assets'))
  for (const [file, body] of Object.entries(files)) {
    await writeFile(join(root, 'dist/assets', file), body)
  }
  await writeFile(join(root, 'dist/.vite/manifest.json'), JSON.stringify(manifest))
  return spawnSync(process.execPath, [script], { cwd: root, encoding: 'utf8' })
}

const lazyManifest = {
  'index.html': { file: 'assets/entry.js', isEntry: true, dynamicImports: ['lazy.vue'] },
  'lazy.vue': { file: 'assets/lazy.js', isDynamicEntry: true }
}

test('checks lazy chunk raw size even when the entry is small', async t => {
  const result = await check(t, lazyManifest, { 'entry.js': 'export const app = 1', 'lazy.js': 'x'.repeat(501 * 1024) })
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /lazy.*bundle budget/)
})

test('checks lazy chunk gzip size independently of raw size', async t => {
  const result = await check(t, lazyManifest, { 'entry.js': 'export const app = 1', 'lazy.js': randomBytes(170 * 1024) })
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /gzip/)
})

test('allows a chunk exactly at the raw limit', async t => {
  const result = await check(t, lazyManifest, { 'entry.js': 'export const app = 1', 'lazy.js': 'x'.repeat(500 * 1024) })
  assert.equal(result.status, 0, result.stderr)
})

test('counts transitive static imports in the aggregate entry budget', async t => {
  const result = await check(t, {
    'index.html': { file: 'assets/entry.js', isEntry: true, imports: ['page'] },
    page: { file: 'assets/page.js', imports: ['shared'] },
    shared: { file: 'assets/shared.js' }
  }, {
    'entry.js': Buffer.alloc(64 * 1024),
    'page.js': Buffer.alloc(300 * 1024),
    'shared.js': Buffer.alloc(400 * 1024)
  })
  assert.notEqual(result.status, 0)
  assert.match(result.stderr, /Entry.*bundle budget/)
})

test('excludes dynamic imports and counts shared static imports once', async t => {
  const result = await check(t, {
    'index.html': { file: 'assets/entry.js', isEntry: true, imports: ['shared', 'page', 'shared'], dynamicImports: ['lazy'] },
    shared: { file: 'assets/shared.js' },
    page: { file: 'assets/page.js', imports: ['shared'] },
    lazy: { file: 'assets/lazy.js', isDynamicEntry: true }
  }, {
    'entry.js': Buffer.alloc(100 * 1024), 'entry.js.gz': Buffer.alloc(30 * 1024),
    'shared.js': Buffer.alloc(250 * 1024), 'shared.js.gz': Buffer.alloc(70 * 1024),
    'page.js': Buffer.alloc(200 * 1024), 'page.js.gz': Buffer.alloc(60 * 1024),
    'lazy.js': Buffer.alloc(400 * 1024), 'lazy.js.gz': Buffer.alloc(150 * 1024)
  })
  assert.equal(result.status, 0, result.stderr)
  assert.match(result.stdout, /550\.00 KiB/)
  assert.match(result.stdout, /160\.00 KiB/)
})
