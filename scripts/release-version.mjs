/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { appendFileSync } from 'node:fs'
import { pathToFileURL } from 'node:url'

export function classifyReleaseVersion(version) {
  const match = typeof version === 'string'
    && version.match(/^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?$/)
  if (!match || match[0] !== version
      || match[4]?.split('.').some(part => /^0\d+$/.test(part))) {
    throw new Error(`Invalid release version: ${version}`)
  }
  // SemVer excludes underscores, so build metadata stays distinct from prerelease tags.
  return { version, prerelease: Boolean(match[4]), imageTag: version.replace('+', '_') }
}

export function resolveReleaseVersion(env) {
  if (env.EVENT_NAME !== 'push' || env.REF_TYPE !== 'tag' || !env.REF_NAME?.startsWith('v')) {
    throw new Error('Releases must use a v-prefixed tag push')
  }
  return classifyReleaseVersion(env.REF_NAME.slice(1))
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const { version, prerelease, imageTag } = resolveReleaseVersion(process.env)
  appendFileSync(process.env.GITHUB_OUTPUT, `value=${version}\nprerelease=${prerelease}\nimage-tag=${imageTag}\n`)
}
