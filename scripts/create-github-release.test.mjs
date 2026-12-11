/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { createGithubRelease } from './create-github-release.mjs'

const sha = 'a'.repeat(40)
const other = 'b'.repeat(40)
const options = { repository: 'yicore/yicore', tag: 'v0.1.0', version: '0.1.0', sha }

function fakeGh(refs, tags = {}) {
  const calls = []
  return {
    calls,
    run(args) {
      calls.push(args)
      if (args[0] === 'api') {
        if (args[1].includes('matching-refs')) return JSON.stringify(refs)
        return JSON.stringify(tags[args[1].split('/').at(-1)])
      }
      return ''
    }
  }
}

test('new tag targets the build commit even if the default branch advances', () => {
  const gh = fakeGh([])
  createGithubRelease(options, gh.run)
  const create = gh.calls.find(args => args[0] === 'release')
  assert.equal(create[create.indexOf('--target') + 1], sha)
  assert.ok(!create.includes(other))
})

test('an existing lightweight tag must point to the build commit', () => {
  const gh = fakeGh([{ ref: 'refs/tags/v0.1.0', object: { type: 'commit', sha: other } }])
  assert.throws(() => createGithubRelease(options, gh.run), /does not match/)
  assert.ok(gh.calls.every(args => args[0] !== 'release'))
})

test('annotated tags are dereferenced before verifying the commit', () => {
  for (const target of [sha, other]) {
    const gh = fakeGh([{ ref: 'refs/tags/v0.1.0', object: { type: 'tag', sha: 'c'.repeat(40) } }], {
      ['c'.repeat(40)]: { object: { type: 'commit', sha: target } }
    })
    if (target === sha) createGithubRelease(options, gh.run)
    else assert.throws(() => createGithubRelease(options, gh.run), /does not match/)
  }
})

test('prefix matches do not masquerade as the exact release tag', () => {
  const gh = fakeGh([{ ref: 'refs/tags/v0.1.0-rc1', object: { type: 'commit', sha: other } }])
  createGithubRelease(options, gh.run)
  assert.equal(gh.calls.at(-1)[0], 'release')
})

test('API failures stop release creation instead of being treated as a missing tag', () => {
  assert.throws(() => createGithubRelease(options, () => { throw new Error('API unavailable') }),
    /API unavailable/)
})

test('release workflow passes github.sha to the verified release helper', () => {
  const workflow = readFileSync(new URL('../.github/workflows/release.yml', import.meta.url), 'utf8')
  assert.match(workflow, /RELEASE_SHA:\s*\$\{\{\s*github\.sha\s*\}\}/)
  assert.match(workflow, /node scripts\/create-github-release\.mjs/)
})

for (const [version, prerelease] of [
  ['1.2.3', false],
  ['1.2.3+build.4', false],
  ['1.2.3-rc.1', true],
  ['1.2.3-beta.2', true],
  ['1.2.3-rc.1+build.4', true]
]) {
  test(`GitHub release classifies ${version} as prerelease=${prerelease}`, () => {
    const gh = fakeGh([])
    createGithubRelease({ ...options, version, tag: `v${version}` }, gh.run)
    const create = gh.calls.find(args => args[0] === 'release')
    assert.equal(create.includes('--prerelease'), prerelease)
    assert.equal(create[create.indexOf('--target') + 1], sha)
  })
}

test('invalid SemVer metadata stops before any GitHub request', () => {
  for (const version of ['01.2.3', '1.2.3-01', '1.2.3-rc..1', '1.2.3+build..4']) {
    const gh = fakeGh([])
    assert.throws(() => createGithubRelease({ ...options, version, tag: `v${version}` }, gh.run),
      /Invalid release/)
    assert.deepEqual(gh.calls, [])
  }
})
