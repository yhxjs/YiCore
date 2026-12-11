/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readdir, readFile } from 'node:fs/promises'
import { resolve, basename } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = new URL('../', import.meta.url)
async function javaTests(directory) {
  const found = new Map()
  for (const entry of await readdir(directory, { withFileTypes: true })) {
    const path = resolve(directory, entry.name)
    if (entry.isDirectory()) for (const [name, source] of await javaTests(path)) found.set(name, source)
    else if (entry.name.endsWith('.java')) found.set(basename(entry.name, '.java'), await readFile(path, 'utf8'))
  }
  return found
}

test('contribution guide test selectors reference existing classes and methods', async () => {
  const tests = new Map()
  for (const module of await readdir(root, { withFileTypes: true })) {
    if (!module.isDirectory() || !module.name.startsWith('yicore-')) continue
    try {
      for (const [name, source] of await javaTests(fileURLToPath(new URL(`${module.name}/src/test/java/`, root)))) tests.set(name, source)
    } catch (error) { if (error.code !== 'ENOENT') throw error }
  }
  assert.ok(tests.size > 100, 'Expected the reactor test sources to be available')
  for (const guide of ['CONTRIBUTING.md', 'CONTRIBUTING_EN.md']) {
    const markdown = await readFile(new URL(guide, root), 'utf8')
    const selectors = [...markdown.matchAll(/-Dtest=([^"\s]+)/g)]
    assert.ok(selectors.length >= 3, `${guide} must describe targeted test groups`)
    for (const [, selector] of selectors) for (const item of selector.split(',')) {
      const [name, method] = item.split('#')
      assert.ok(tests.has(name), `${guide}: missing test class ${name}`)
      if (method) assert.match(tests.get(name), new RegExp(`\\b${method}\\s*\\(`), `${guide}: missing test method ${item}`)
    }
  }
})
