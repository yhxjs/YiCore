/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
export function releaseGateViolations(ci, release) {
  const job = (source, name) => source.match(new RegExp(`^  ${name}:[\\s\\S]*?(?=^  [a-z][a-z-]*:|$(?![\\s\\S]))`, 'm'))?.[0] ?? ''
  const violations = []
  for (const [label, source] of [['CI', ci], ['release', release]]) {
    const triggers = source.match(/^on:\s*\n([\s\S]*?)(?=^\S)/m)?.[1] ?? ''
    if (!/^\s*push:\s+tags:\s+-\s*["']?v\*["']?\s*$/.test(triggers)) {
      violations.push(`${label} must run only on v-prefixed tag pushes`)
    }
  }
  for (const [label, backend] of [['CI', job(ci, 'backend')], ['release', job(release, 'backend-verify')]]) {
    const reactor = backend.match(/- name: Test full reactor[\s\S]*?(?=\n      - name:)/)?.[0] ?? ''
    if (!/clean verify\b/.test(reactor) || /clean package\b|-D(?:skipTests|skipITs|maven\.test\.skip)(?:=true)?\b/.test(reactor)) {
      violations.push(`${label} full reactor must run clean verify without skipping tests`)
    }
    if (!/run: node scripts\/verify-worker-failsafe-report\.mjs/.test(backend)) {
      violations.push(`${label} must require successful non-skipped worker Failsafe evidence`)
    }
  }
  const smoke = job(release, 'image-smoke'), promote = job(release, 'promote')
  if (!/needs: images/.test(smoke)
      || !/arch: amd64\s+runner: ubuntu-24\.04\s/.test(smoke)
      || !/arch: arm64\s+runner: ubuntu-24\.04-arm\s/.test(smoke)
      || !/name: release-image-server/.test(smoke)
      || !/run: node scripts\/smoke-final-image\.mjs staging\/release-image\.json/.test(smoke)
      || !/if: always\(\)\s+run: node scripts\/smoke-final-image\.mjs --cleanup/.test(smoke)) {
    violations.push('release requires native amd64 and arm64 immutable server image smoke with unconditional cleanup')
  }
  if (!/needs: \[version, images, image-smoke\]/.test(promote)
      || /Promote verified release tags/.test(job(release, 'images'))
      || !/needs: \[version, promote\]/.test(job(release, 'github-release'))) {
    violations.push('all stable image tags and the GitHub release must wait for every final-image smoke gate')
  }
  return violations
}
