/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { readFile, stat } from 'node:fs/promises'
import { resolve } from 'node:path'
import { gzipSync } from 'node:zlib'

const MAX_ENTRY_BYTES = 650 * 1024
const MAX_ENTRY_GZIP_BYTES = 200 * 1024
const MAX_CHUNK_BYTES = 500 * 1024
const MAX_CHUNK_GZIP_BYTES = 160 * 1024
const manifestPath = resolve('dist/.vite/manifest.json')

const manifest = JSON.parse(await readFile(manifestPath, 'utf8'))
const entries = Object.entries(manifest).filter(([, value]) => value.isEntry)
if (entries.length !== 1) {
  throw new Error(`Expected one Vite entry in ${manifestPath}, found ${entries.length}`)
}

const [[source, entry]] = entries
const visited = new Set()
const files = new Set()

function visit(key) {
  if (visited.has(key)) return
  const chunk = manifest[key]
  if (!chunk) throw new Error(`Missing static import ${key} in ${manifestPath}`)
  visited.add(key)
  if (chunk.file.endsWith('.js')) files.add(chunk.file)
  for (const imported of chunk.imports ?? []) visit(imported)
}

visit(source)

async function gzipSize(path) {
  try {
    return (await stat(`${path}.gz`)).size
  } catch (error) {
    if (error.code !== 'ENOENT') throw error
    return gzipSync(await readFile(path)).length
  }
}

const allFiles = new Set(Object.values(manifest)
  .map(chunk => chunk.file).filter(file => file.endsWith('.js')))
const sizes = new Map(await Promise.all([...allFiles].map(async file => {
  const path = resolve('dist', file)
  const [raw, gzip] = await Promise.all([stat(path), gzipSize(path)])
  return [file, { raw: raw.size, gzip }]
})))
const rawBytes = [...files].reduce((total, file) => total + sizes.get(file).raw, 0)
const gzipBytes = [...files].reduce((total, file) => total + sizes.get(file).gzip, 0)

const formatKiB = (bytes) => `${(bytes / 1024).toFixed(2)} KiB`
const failures = []
if (rawBytes > MAX_ENTRY_BYTES) {
  failures.push(`raw ${formatKiB(rawBytes)} > ${formatKiB(MAX_ENTRY_BYTES)}`)
}
if (gzipBytes > MAX_ENTRY_GZIP_BYTES) {
  failures.push(`gzip ${formatKiB(gzipBytes)} > ${formatKiB(MAX_ENTRY_GZIP_BYTES)}`)
}
if (failures.length > 0) {
  throw new Error(`Entry ${source} exceeds bundle budget: ${failures.join(', ')}`)
}

console.log(
  `Entry ${source} and ${files.size - 1} static imports: raw ${formatKiB(rawBytes)}, gzip ${formatKiB(gzipBytes)}`
)

for (const [file, size] of sizes) {
  const failures = []
  if (size.raw > MAX_CHUNK_BYTES) failures.push(`raw ${formatKiB(size.raw)} > ${formatKiB(MAX_CHUNK_BYTES)}`)
  if (size.gzip > MAX_CHUNK_GZIP_BYTES) failures.push(`gzip ${formatKiB(size.gzip)} > ${formatKiB(MAX_CHUNK_GZIP_BYTES)}`)
  if (failures.length) throw new Error(`Chunk ${file} exceeds bundle budget: ${failures.join(', ')}`)
}
console.log(`All ${sizes.size} JS chunks satisfy raw ${formatKiB(MAX_CHUNK_BYTES)} / gzip ${formatKiB(MAX_CHUNK_GZIP_BYTES)} budgets`)
