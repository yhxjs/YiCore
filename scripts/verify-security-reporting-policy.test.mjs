/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'

test('unconfirmed private reporting channels are not advertised by issue templates', () => {
  const policy = readFileSync(new URL('../SECURITY.md', import.meta.url), 'utf8')
  const issueConfig = readFileSync(new URL('../.github/ISSUE_TEMPLATE/config.yml', import.meta.url), 'utf8')
  assert.match(policy, /private reporting channel has not yet been enabled/)
  const activeConfig = issueConfig.split(/\r?\n/).filter(line => !line.trimStart().startsWith('#')).join('\n')
  assert.doesNotMatch(activeConfig, /security\/advisories|name:\s*.*(?:security|vulnerability)/i)
})
