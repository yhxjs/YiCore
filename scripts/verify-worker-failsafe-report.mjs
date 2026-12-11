/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { readFile } from 'node:fs/promises'
import { pathToFileURL } from 'node:url'

export function verifyWorkerReport(report) {
  const suite = report?.match(/<testsuite\s[^>]*>/)?.[0] ?? ''
  const count = name => Number(suite.match(new RegExp(`\\b${name}="(\\d+)"`))?.[1] ?? NaN)
  if (!(count('tests') > 0) || ['failures', 'errors', 'skipped'].some(name => count(name) !== 0)) {
    throw new Error('ShadedJarNoticeIT Failsafe evidence must contain executed tests with zero failures, errors and skips')
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    const report = await readFile('yicore-script-worker/target/failsafe-reports/TEST-com.yicore.script.worker.ShadedJarNoticeIT.xml', 'utf8')
    verifyWorkerReport(report)
    console.log('Worker shaded JAR Failsafe integration test executed successfully.')
  } catch {
    console.error('Missing or unsuccessful ShadedJarNoticeIT Failsafe report; run the full reactor with clean verify.')
    process.exitCode = 1
  }
}
