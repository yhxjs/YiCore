/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { runInNewContext } from 'node:vm'
import { releaseGateViolations } from './release-gate-policy.mjs'
import { classifyReleaseVersion } from './release-version.mjs'

const workflow = readFileSync(new URL('../.github/workflows/release.yml', import.meta.url), 'utf8')
const backend = workflow.match(/^  backend-verify:[\s\S]*?(?=^  [a-z][a-z-]*:|$(?![\s\S]))/m)?.[0]
const ci = readFileSync(new URL('../.github/workflows/ci.yml', import.meta.url), 'utf8')

test('release policy accepts the guarded workflows and requires verification before publication', () => {
  assert.deepEqual(releaseGateViolations(ci, workflow), [])
  assert.ok(releaseGateViolations(ci.replace('clean verify', 'clean package'), workflow).some(v => v.includes('CI full reactor')))
  assert.ok(releaseGateViolations(ci, workflow.replace('clean verify', 'clean package')).some(v => v.includes('release full reactor')))
  assert.ok(releaseGateViolations(ci, workflow.replace('node scripts/verify-worker-failsafe-report.mjs', 'echo skipped')).some(v => v.includes('Failsafe')))
  assert.ok(releaseGateViolations(ci, workflow.replace('needs: [version, images, image-smoke]', 'needs: [version, images]')).some(v => v.includes('stable image tags')))
  assert.ok(releaseGateViolations(ci, workflow.replace('runner: ubuntu-24.04-arm', 'runner: ubuntu-24.04')).some(v => v.includes('native amd64 and arm64')))
})

test('the release backend verifies capacity with a local MySQL executable', () => {
  assert.ok(backend, 'release backend verification job must exist')
  assert.match(backend, /apt-get install -y mysql-server/)
  assert.match(backend, /test -x \/usr\/sbin\/mysqld/)
  assert.match(backend, /-Dyicore\.metrics\.capacity=true/)
  assert.match(backend, /-Dyicore\.test\.mysqld=\/usr\/sbin\/mysqld/)
})

test('CI and release reject branch, pull request, manual, and scheduled triggers', () => {
  for (const source of [ci, workflow]) {
    for (const event of ['pull_request:', 'workflow_dispatch:', 'schedule:\n    - cron: "0 0 * * *"']) {
      const changed = source.replace(/^on:\r?\n/m, `on:\n  ${event}\n`)
      assert.ok(releaseGateViolations(changed, changed).some(v => v.includes('only on v-prefixed tag pushes')))
    }
    const branches = source.replace('tags:', 'branches:')
    assert.ok(releaseGateViolations(branches, branches).some(v => v.includes('only on v-prefixed tag pushes')))
  }
})

test('the release backend rejects skipped mandatory integration tests before publishing artifacts', () => {
  assert.ok(backend)
  assert.match(backend, /Assert gated integration tests actually ran/)
  assert.match(backend, /surefire-reports\/\*IntegrationTest\.xml/)
  assert.match(backend, /skipped="\[1-9\]/)
  assert.match(backend, /No \*IntegrationTest\.xml reports/)
  const guard = backend.indexOf('- name: Assert gated integration tests actually ran')
  const artifacts = backend.indexOf('- name: Collect Maven runtime artifacts')
  assert.ok(guard >= 0 && artifacts > guard)
})

test('release version and mutable image channels use the shared SemVer classification', () => {
  const version = workflow.match(/^  version:[\s\S]*?(?=^  [a-z][a-z-]*:)/m)?.[0] ?? ''
  assert.match(version, /prerelease: \$\{\{ steps\.release-version\.outputs\.prerelease \}\}/)
  assert.match(version, /image-tag: \$\{\{ steps\.release-version\.outputs\.image-tag \}\}/)
  assert.match(version, /run: node scripts\/release-version\.mjs/)
  assert.ok(version.indexOf('uses: actions/checkout@') < version.indexOf('run: node scripts/release-version.mjs'))
  for (const field of ['EVENT_NAME', 'REF_NAME', 'REF_TYPE']) {
    assert.match(version, new RegExp(`${field}: \\$\\{\\{`))
  }
  const metadata = workflow.match(/- name: Generate release image metadata[\s\S]*?(?=\n      - name:)/)?.[0] ?? ''
  assert.match(metadata, /flavor: latest=false/)
  assert.match(metadata, /type=raw,value=\$\{\{ needs\.version\.outputs\.image-tag \}\},priority=900/)
  assert.match(metadata, /pattern=\{\{major\}\}\.\{\{minor\}\}[^\n]+enable=\$\{\{ needs\.version\.outputs\.prerelease == 'false' \}\}/)
  assert.match(metadata, /type=raw,value=latest,enable=\$\{\{ github\.event_name == 'push' && needs\.version\.outputs\.prerelease == 'false' \}\}/)
  assert.doesNotMatch(metadata, /startsWith\(github\.ref/)
})

test('workflow latest condition retains stable push and excludes every manual or prerelease version', () => {
  const condition = workflow.match(/type=raw,value=latest,enable=\$\{\{ (.+) \}\}/)?.[1]
  assert.ok(condition)
  for (const event of ['push', 'workflow_dispatch']) {
    for (const [version, stable] of [
      ['1.2.3', true], ['1.2.3+build.4', true], ['1.2.3-rc.1', false],
      ['1.2.3-beta.2', false], ['1.2.3-rc.1+build.4', false]
    ]) {
      const classified = classifyReleaseVersion(version)
      const enabled = runInNewContext(condition, {
        github: { event_name: event }, needs: { version: { outputs: { prerelease: String(classified.prerelease) } } }
      })
      assert.equal(enabled, event === 'push' && stable, `${event}: ${version}`)
    }
  }
})

test('supply-chain policy recognizes the shared tag-only release gate', () => {
  const result = spawnSync(process.execPath, [fileURLToPath(new URL('./verify-supply-chain-policy.mjs', import.meta.url))], { encoding: 'utf8' })
  assert.equal(result.status, 0, result.stderr || result.stdout)
})

test('CHANGELOG validation matches build metadata as literal text', () => {
  const changelog = workflow.match(/- name: Require finalized CHANGELOG entry[\s\S]*?(?=\n  [a-z][a-z-]*:)/)?.[0] ?? ''
  assert.match(changelog, /awk -v header="## \[\$\{VERSION\}\]" 'index\(\$0, header\) == 1 \{ print \}' CHANGELOG\.md/)
  assert.doesNotMatch(changelog, /grep -E/)
})
