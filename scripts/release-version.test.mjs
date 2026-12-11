/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { existsSync, mkdtempSync, readFileSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { test } from 'node:test'

const script = fileURLToPath(new URL('./release-version.mjs', import.meta.url))

function resolveVersion(env) {
  assert.ok(existsSync(script), 'the shared release version resolver must exist')
  const directory = mkdtempSync(join(tmpdir(), 'yicore-release-version-'))
  try {
    const output = join(directory, 'output')
    const result = spawnSync(process.execPath, [script], {
      encoding: 'utf8',
      env: { ...process.env, DEFAULT_BRANCH: 'main', GITHUB_OUTPUT: output, ...env }
    })
    return { ...result, output: existsSync(output) ? readFileSync(output, 'utf8') : '' }
  } finally {
    rmSync(directory, { recursive: true, force: true })
  }
}

for (const event of ['push', 'workflow_dispatch']) {
  for (const [version, prerelease] of [
    ['1.2.3', false], ['1.2.3+build.4', false], ['1.2.3-rc.1', true],
    ['1.2.3-beta.2', true], ['1.2.3-rc.1+build.4', true]
  ]) {
    test(`${event} classifies ${version} consistently`, () => {
      const result = resolveVersion({ EVENT_NAME: event, INPUT_VERSION: `v${version}`,
        REF_NAME: event === 'push' ? `v${version}` : 'main', REF_TYPE: event === 'push' ? 'tag' : 'branch' })
      assert.equal(result.status, 0, result.stderr)
      assert.equal(result.output, `value=${version}\nprerelease=${prerelease}\nimage-tag=${version.replace('+', '_')}\n`)
    })
  }
}

test('manual version accepts input without the v prefix', () => {
  const result = resolveVersion({ EVENT_NAME: 'workflow_dispatch', INPUT_VERSION: '1.2.3', REF_NAME: 'main', REF_TYPE: 'branch' })
  assert.equal(result.status, 0, result.stderr)
  assert.equal(result.output, 'value=1.2.3\nprerelease=false\nimage-tag=1.2.3\n')
})

test('build metadata image tags cannot collide with prerelease tags', () => {
  const build = resolveVersion({ EVENT_NAME: 'push', REF_NAME: 'v1.2.3+build.4', REF_TYPE: 'tag' })
  const prerelease = resolveVersion({ EVENT_NAME: 'push', REF_NAME: 'v1.2.3-build.4', REF_TYPE: 'tag' })
  assert.equal(build.status, 0, build.stderr)
  assert.equal(prerelease.status, 0, prerelease.stderr)
  assert.match(build.output, /image-tag=1\.2\.3_build\.4\n/)
  assert.match(prerelease.output, /image-tag=1\.2\.3-build\.4\n/)
})

for (const env of [
  { EVENT_NAME: 'workflow_dispatch', INPUT_VERSION: '1.2.3', REF_NAME: 'feature', REF_TYPE: 'branch' },
  { EVENT_NAME: 'workflow_dispatch', INPUT_VERSION: '1.2.3', REF_NAME: 'main', REF_TYPE: 'tag' },
  { EVENT_NAME: 'push', REF_NAME: 'v1.2.3', REF_TYPE: 'branch' },
  { EVENT_NAME: 'push', REF_NAME: '1.2.3', REF_TYPE: 'tag' },
  { EVENT_NAME: 'pull_request', REF_NAME: 'v1.2.3', REF_TYPE: 'tag' }
]) {
  test(`invalid release source is rejected: ${JSON.stringify(env)}`, () => {
    const result = resolveVersion(env)
    assert.notEqual(result.status, 0)
    assert.equal(result.output, '')
  })
}

test('invalid SemVer and output injection are rejected without publishing outputs', () => {
  for (const version of ['01.2.3', '1.2.3-01', '1.2.3-rc..1', '1.2.3+build..4', '1.2.3\nprerelease=false']) {
    const result = resolveVersion({ EVENT_NAME: 'workflow_dispatch', INPUT_VERSION: version, REF_NAME: 'main', REF_TYPE: 'branch' })
    assert.notEqual(result.status, 0)
    assert.equal(result.output, '')
    assert.match(result.stderr, /Invalid release version/)
  }
})
