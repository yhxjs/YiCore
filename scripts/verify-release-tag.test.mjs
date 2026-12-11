/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { verifyReleaseTag } from './verify-release-tag.mjs'

const tag = 'ghcr.io/yicore/yicore-server:1.2.3'
const digest = `sha256:${'a'.repeat(64)}`
const other = `sha256:${'b'.repeat(64)}`
const found = value => ({ status: 0, stdout: `Name: ${tag}\nMediaType: application/vnd.oci.image.index.v1+json\nDigest: ${value}\n`, stderr: '' })
const missing = { status: 1, stdout: '', stderr: `ERROR: ${tag}: not found` }

test('an absent immutable release tag can be promoted', () => {
  assert.equal(verifyReleaseTag({ tag, digest }, args => {
    assert.deepEqual(args, ['buildx', 'imagetools', 'inspect', tag])
    return missing
  }), 'absent')
})

test('a promotion accepted before a lost response can safely resume at the same digest', () => {
  let registry = missing
  assert.equal(verifyReleaseTag({ tag, digest }, () => registry), 'absent')
  // The registry accepted the immutable tag before the client lost its response.
  registry = found(digest)
  assert.equal(verifyReleaseTag({ tag, digest }, () => registry), 'matching')
})

test('an immutable release tag at a different digest is never overwritten', () => {
  assert.throws(() => verifyReleaseTag({ tag, digest }, () => found(other)), /different digest/)
})

test('a successful inspection without one trustworthy top-level digest fails closed', () => {
  for (const stdout of ['', `Digest: ${digest}\nDigest: ${other}`, 'Digest: invalid']) {
    assert.throws(() => verifyReleaseTag({ tag, digest }, () => ({ status: 0, stdout, stderr: '' })), /digest/)
  }
})

test('authentication, transport and unrelated not-found failures are not absence evidence', () => {
  for (const stderr of ['401 Unauthorized', '403 Forbidden', 'network timeout', 'host not found',
    'executable not found', `unauthorized: ${tag}: not found`]) {
    assert.throws(() => verifyReleaseTag({ tag, digest }, () => ({ status: 1, stdout: '', stderr })), /Unable to verify/)
  }
})

test('invalid identity and process launch failures fail before promotion', () => {
  for (const input of [{ tag: 'other:latest', digest }, { tag, digest: 'sha256:invalid' }]) {
    assert.throws(() => verifyReleaseTag(input, () => assert.fail('must not run')), /Invalid/)
  }
  assert.throws(() => verifyReleaseTag({ tag, digest }, () => ({ status: null, error: new Error('missing docker') })), /Unable to verify/)
})

test('workflow verifies the gated digest before promotion and checks out the helper', () => {
  const source = readFileSync(new URL('../.github/workflows/release.yml', import.meta.url), 'utf8')
  const promote = source.match(/^  promote:[\s\S]*?(?=^  [a-z][a-z-]*:)/m)?.[0] ?? ''
  assert.match(promote, /uses: actions\/checkout@[a-f0-9]{40}/)
  assert.match(promote, /FULL_TAG:\s*\$\{\{\s*fromJSON\(steps\.release-metadata\.outputs\.json\)\.tags\[0\]\s*\}\}/)
  assert.match(promote, /node scripts\/verify-release-tag\.mjs/)
  assert.ok(promote.indexOf('node scripts/verify-release-tag.mjs') < promote.indexOf('docker buildx imagetools create'))
})
