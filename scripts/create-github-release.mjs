/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { execFileSync } from 'node:child_process'
import { pathToFileURL } from 'node:url'
import { classifyReleaseVersion } from './release-version.mjs'

export function createGithubRelease({ repository, tag, version, sha }, run) {
  const { prerelease } = classifyReleaseVersion(version)
  if (!repository || !/^[a-f0-9]{40}$/i.test(sha) || tag !== `v${version}`) {
    throw new Error('Invalid release metadata')
  }
  // matching-refs returns [] for a missing tag and fails on API errors.
  const refs = JSON.parse(run(['api', `repos/${repository}/git/matching-refs/tags/${tag}`]))
  let target = refs.find(ref => ref.ref === `refs/tags/${tag}`)?.object
  const visited = new Set()
  while (target?.type === 'tag') {
    if (visited.has(target.sha)) throw new Error('Cyclic annotated tag')
    visited.add(target.sha)
    target = JSON.parse(run(['api', `repos/${repository}/git/tags/${target.sha}`])).object
  }
  if (target && (target.type !== 'commit' || target.sha !== sha)) {
    throw new Error(`Release tag ${tag} does not match the build commit`)
  }
  run(['release', 'create', tag, '--repo', repository, '--target', sha,
    '--title', `v${version}`, '--notes-file', 'notes.md', ...(prerelease ? ['--prerelease'] : [])])
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  createGithubRelease({ repository: process.env.GITHUB_REPOSITORY, tag: process.env.TAG,
    version: process.env.VERSION, sha: process.env.RELEASE_SHA },
  args => execFileSync('gh', args, { encoding: 'utf8' }))
}
