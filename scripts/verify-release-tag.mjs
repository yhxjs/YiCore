/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { spawnSync } from 'node:child_process'
import { pathToFileURL } from 'node:url'

export function verifyReleaseTag({ tag, digest }, run) {
  if (!/^ghcr\.io\/[a-z0-9/_.-]+:[a-zA-Z0-9_.-]+$/.test(tag ?? '')
      || !/^sha256:[0-9a-f]{64}$/.test(digest ?? '')) {
    throw new Error('Invalid release image identity')
  }
  const result = run(['buildx', 'imagetools', 'inspect', tag])
  if (result.error || result.status == null) throw new Error('Unable to verify release tag')
  if (result.status === 0) {
    // Only the unindented top-level Digest is the image index identity.
    // Platform manifest digests below Manifests must not authorize a retry.
    const matches = [...(result.stdout ?? '').matchAll(/^Digest:\s+(sha256:[0-9a-f]{64})\s*$/gm)]
    if (matches.length !== 1) throw new Error('Unable to read one release image digest')
    if (matches[0][1] !== digest) throw new Error('Immutable release tag has a different digest')
    return 'matching'
  }
  const detail = `${result.stdout ?? ''}\n${result.stderr ?? ''}`.toLowerCase()
  if (!/unauthorized|forbidden|authentication|\b40[13]\b/.test(detail)
      && (detail.includes('manifest unknown') || detail.includes(`${tag.toLowerCase()}: not found`))) {
    return 'absent'
  }
  throw new Error('Unable to verify release tag')
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const state = verifyReleaseTag({ tag: process.env.FULL_TAG, digest: process.env.DIGEST },
    args => spawnSync('docker', args, { encoding: 'utf8' }))
  console.log(`Immutable release tag verified: ${state}`)
}
