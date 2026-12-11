/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { readdirSync, readFileSync } from 'node:fs'
import { relative, resolve } from 'node:path'

const sourceRoot = resolve(process.argv[2] ?? 'src')
const violations = []

function scan(directory) {
  for (const entry of readdirSync(directory, { withFileTypes: true })) {
    const path = resolve(directory, entry.name)
    if (entry.isDirectory()) {
      scan(path)
    } else if (entry.isFile() && !entry.name.endsWith('.d.ts')
        && (entry.name.endsWith('.ts') || entry.name.endsWith('.vue'))) {
      readFileSync(path, 'utf8').split(/\r?\n/).forEach((line, index) => {
        if (/\bas\s+any\b|:\s*any\b|<any>|as\s+unknown\s+as\b/.test(line)) {
          violations.push(`${relative(sourceRoot, path)}:${index + 1}: ${line.trim()}`)
        }
      })
    }
  }
}

scan(sourceRoot)
if (violations.length > 0) {
  console.error(`Unsafe type escapes:\n${violations.join('\n')}`)
  process.exitCode = 1
} else {
  console.log('First-party source type safety policy passed')
}
