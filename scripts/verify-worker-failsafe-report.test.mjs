/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import assert from 'node:assert/strict'
import { test } from 'node:test'
import { verifyWorkerReport } from './verify-worker-failsafe-report.mjs'

test('accepts an actually executed successful shaded JAR integration test', () => {
  verifyWorkerReport('<testsuite tests="1" failures="0" errors="0" skipped="0"><testcase name="shadedJarContainsThirdPartyNotices"/></testsuite>')
})

for (const [label, report] of [
  ['missing', null],
  ['empty', ''],
  ['zero tests', '<testsuite tests="0" failures="0" errors="0" skipped="0"/>'],
  ['skipped', '<testsuite tests="1" failures="0" errors="0" skipped="1"/>'],
  ['failed', '<testsuite tests="1" failures="1" errors="0" skipped="0"/>'],
  ['error', '<testsuite tests="1" failures="0" errors="1" skipped="0"/>'],
  ['missing counts', '<testsuite tests="1"/>']
]) test(`rejects ${label} Failsafe evidence`, () => assert.throws(() => verifyWorkerReport(report)))
