/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import assert from 'node:assert/strict'
import { execFile } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { mkdir, readFile, writeFile, unlink, rmdir } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import path from 'node:path'
import { promisify } from 'node:util'
import { pathToFileURL } from 'node:url'

const mysql = 'mysql:8.0@sha256:7dcddc01f13bab2f15cde676d44d01f61fc9f99fe7785e86196dfc07d358ae2b'
const execute = promisify(execFile)
const dockerCommand = async (args, input = '') => {
  try {
    const process = execute('docker', args, { timeout: 180_000, windowsHide: true, maxBuffer: 1024 * 1024 })
    process.child.stdin.end(input)
    return (await process).stdout.trim()
  } catch {
    // Docker diagnostics can contain container environment; never forward raw stderr/argv.
    throw new Error(`Docker ${args[0]} failed`)
  }
}
const delay = () => new Promise(resolve => setTimeout(resolve, 2000))
const secret = () => randomBytes(32).toString('hex')

const requestJson = async (url, options, timeoutMs) => {
  const controller = new AbortController()
  let timer
  // Keep the CLI alive until headers and body settle, even if fetch loses its handles.
  const deadline = new Promise((_, reject) => {
    timer = setTimeout(() => {
      reject(new Error('HTTP request timed out'))
      controller.abort()
    }, timeoutMs)
  })
  try {
    return await Promise.race([deadline, (async () => {
      const response = await fetch(url, { ...options, signal: controller.signal })
      return { ok: response.ok, status: response.status, data: response.ok ? await response.json() : null }
    })()])
  } finally {
    clearTimeout(timer)
  }
}

export async function cleanup(prefix, docker = dockerCommand) {
  assert.match(prefix, /^yicore-smoke-[a-zA-Z0-9-]+$/, 'invalid smoke resource prefix')
  await Promise.allSettled([
    docker(['rm', '-f', '-v', `${prefix}-server`]),
    docker(['rm', '-f', '-v', `${prefix}-mysql`])
  ])
  await docker(['network', 'rm', prefix]).catch(() => {})
  const directory = path.join(tmpdir(), prefix)
  await Promise.all(['mysql.env', 'server.env'].map(name => unlink(path.join(directory, name)).catch(() => {})))
  await rmdir(directory).catch(error => { if (error.code !== 'ENOENT') throw error })
}

export async function smokeFinalImage({ image, platform, prefix }, options = {}) {
  assert.match(image, /^ghcr\.io\/[a-z0-9/_.-]+@sha256:[0-9a-f]{64}$/, 'immutable GHCR digest required')
  assert.match(platform, /^linux\/(amd64|arm64)$/)
  assert.match(prefix, /^yicore-smoke-[a-zA-Z0-9-]+$/)
  const docker = options.docker ?? dockerCommand
  const pause = options.delay ?? delay
  const attempts = options.attempts ?? 90
  const arch = platform.split('/')[1]
  const nativeArch = (await docker(['info', '--format', '{{.Architecture}}'])).trim()
  assert.equal(({ x86_64: 'amd64', aarch64: 'arm64' }[nativeArch] ?? nativeArch), arch, 'native architecture required')
  const directory = path.join(tmpdir(), prefix)
  await mkdir(directory, { mode: 0o700 })
  const mysqlEnv = path.join(directory, 'mysql.env')
  const serverEnv = path.join(directory, 'server.env')
  const dbPassword = secret(), bootstrapToken = secret()
  try {
    await writeFile(mysqlEnv, `MYSQL_ROOT_PASSWORD=${dbPassword}\nMYSQL_DATABASE=yicore\n`, { mode: 0o600 })
    await writeFile(serverEnv, [
      `YICORE_DB_URL=jdbc:mysql://${prefix}-mysql:3306/yicore?useUnicode=true&characterEncoding=utf8&serverTimezone=UTC`,
      'YICORE_DB_USER=root', `YICORE_DB_PASSWORD=${dbPassword}`,
      `YICORE_JWT_SECRET=${secret()}`, `YICORE_BOOTSTRAP_TOKEN=${bootstrapToken}`,
      'YICORE_REDIS_ENABLED=false', 'YICORE_WORKER_MAX_PER_LANGUAGE=1',
      'YICORE_EXECUTION_FINALIZATION_JOURNAL_DIR=/var/lib/yicore/finalization'
    ].join('\n') + '\n', { mode: 0o600 })
    await docker(['network', 'create', prefix])
    await docker(['pull', '--platform', platform, image])
    const [pulled] = JSON.parse(await docker(['image', 'inspect', image]))
    assert.equal(pulled.Architecture, arch, 'pulled image architecture mismatch')
    await docker(['pull', '--platform', platform, mysql])
    await docker(['run', '-d', '--name', `${prefix}-mysql`, '--network', prefix, '--platform', platform,
      '--env-file', mysqlEnv, '--health-cmd', 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysqladmin ping -h 127.0.0.1 -uroot --silent',
      '--health-interval', '2s', '--health-timeout', '5s', '--health-retries', '90', mysql])
    console.log('Final image smoke: waiting for database readiness')
    let databaseReady = false
    for (let attempt = 0; attempt < attempts; attempt++) {
      if ((await docker(['inspect', '--format', '{{.State.Health.Status}}', `${prefix}-mysql`])).trim() === 'healthy') {
        databaseReady = true
        break
      }
      await pause()
    }
    assert.ok(databaseReady, 'database readiness failed')
    await docker(['run', '-d', '--name', `${prefix}-server`, '--network', prefix, '--platform', platform,
      '--env-file', serverEnv, '--publish', '127.0.0.1::8714', '--read-only', '--cap-drop', 'ALL',
      '--security-opt', 'no-new-privileges:true', '--pids-limit', '512', '--memory', '2g',
      '--tmpfs', '/tmp/yicore:rw,size=256m,uid=10001,gid=10001,mode=0700',
      '--tmpfs', '/var/lib/yicore/finalization:rw,size=64m,uid=10001,gid=10001,mode=0700', image])
    const [running] = JSON.parse(await docker(['inspect', `${prefix}-server`]))
    assert.ok(running.Image === pulled.Id && running.Config.Image === image, 'running image identity mismatch')
    const address = (await docker(['port', `${prefix}-server`, '8714/tcp'])).trim()
    assert.match(address, /^127\.0\.0\.1:\d+$/, 'smoke must bind loopback only')
    const baseUrl = `http://${address}`
    console.log('Final image smoke: waiting for server readiness')
    let ready = false
    for (let attempt = 0; attempt < attempts; attempt++) {
      try {
        const response = await requestJson(`${baseUrl}/actuator/health/readiness`, {}, 5000)
        if (response.ok && response.data.status === 'UP') { ready = true; break }
      } catch { /* Startup connection failures are retried within the readiness budget. */ }
      await pause()
    }
    assert.ok(ready, 'final image readiness failed')
    let token
    const api = async (method, endpoint, data, extraHeaders = {}) => {
      const response = await requestJson(`${baseUrl}${endpoint}`, {
        method,
        headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}), ...extraHeaders },
        ...(data === undefined ? {} : { body: JSON.stringify(data) })
      }, 120_000)
      assert.ok(response.ok, `HTTP ${response.status} from ${endpoint}`)
      const envelope = response.data
      assert.equal(envelope.code, 200, `API failure at ${endpoint}`)
      return envelope.data
    }
    const post = (endpoint, data, extraHeaders) => api('POST', endpoint, data, extraHeaders)
    const credentials = { username: 'smoke-admin', password: `${secret()}Aa1!` }
    await post('/api/auth/init', credentials, { 'X-Bootstrap-Token': bootstrapToken })
    token = (await post('/api/auth/login?client=api', credentials)).token
    assert.ok(token, 'API login must return a token')
    for (const language of ['groovy', 'js']) {
      console.log(`Final image smoke: verifying published ${language} execution`)
      const scriptCode = `smoke-${language}`
      const scriptData = 'return input.left * input.right;'
      const script = await post('/api/engine/script/authoring', {
        scriptCode, scriptName: scriptCode, language, enable: 1,
        scriptData
      })
      const version = { id: script.id, versionNo: script.draftVersionNo, sourceHash: script.sourceHash }
      assert.equal((await post(`/api/engine/script/${script.id}/validate`, version)).success, true, `${language} validation failed`)
      assert.equal((await post(`/api/engine/script/${script.id}/publish`, version)).publishedVersionNo,
        version.versionNo, `${language} script publication version mismatch`)
      // Only component rules accept SCRIPT nodes. A public flow exercises the complete
      // published registry -> component -> script host path in the running Server.
      const inputSchema = { type: 'object', properties: { left: { type: 'number' }, right: { type: 'number' } }, required: ['left', 'right'] }
      const outputSchema = { type: 'object', properties: { actual: { type: 'number' } }, required: ['actual'] }
      const inputs = { left: { kind: 'INPUT', path: ['left'] }, right: { kind: 'INPUT', path: ['right'] } }
      const componentCode = `smoke-component-${language}`
      const componentId = await post('/api/engine/business-components', { code: componentCode, name: componentCode, document: {
        documentVersion: '2.0', inputSchema, outputSchema,
        nodes: [{ id: 'start', kind: 'START', inputs: {} },
          { id: 'script', kind: 'SCRIPT', script: { code: scriptCode, version: String(version.versionNo), language }, inputs, inputSchema,
            outputSchema: { type: 'object', properties: { result: { type: 'number' } }, required: ['result'] } },
          { id: 'end', kind: 'END', inputs: { actual: { kind: 'NODE', nodeId: 'script', path: ['result'] } } }],
        edges: [{ id: 'start-script', source: 'start', target: 'script' }, { id: 'script-end', source: 'script', target: 'end' }]
      } })
      const component = await api('GET', `/api/engine/business-components/${componentId}/authoring`)
      const checked = await post(`/api/engine/business-components/${componentId}/rules/validate`, { revision: component.revision })
      assert.equal(checked.success, true, `${language} component validation failed`)
      const publication = await post(`/api/engine/business-components/${componentId}/publish`, {
        revision: component.revision, implementationHash: checked.compiledHash
      })

      // A newer published script deliberately differs, proving the flow uses its pinned version.
      const currentScript = await api('GET', `/api/engine/script/${script.id}`)
      const newer = await api('PUT', `/api/engine/script/authoring/${script.id}?optimisticVersion=${currentScript.version}`, {
        scriptCode, scriptName: scriptCode, language, enable: 1, scriptData: 'return -1;'
      })
      assert.ok(newer.draftVersionNo > version.versionNo, `${language} script version did not advance`)
      const newerVersion = { id: script.id, versionNo: newer.draftVersionNo, sourceHash: newer.sourceHash }
      assert.equal((await post(`/api/engine/script/${script.id}/validate`, newerVersion)).success, true, `${language} newer script validation failed`)
      assert.equal((await post(`/api/engine/script/${script.id}/publish`, newerVersion)).publishedVersionNo,
        newerVersion.versionNo, `${language} newer script publication version mismatch`)

      const id = await post('/api/engine/flows', { name: `smoke-flow-${language}`, document: {
        documentVersion: '2.0', inputSchema, outputSchema,
        nodes: [{ id: 'start', name: 'Start', kind: 'START', x: 0, y: 0, inputs: {} },
          { id: 'component', kind: 'COMPONENT', componentCode, componentVersion: publication.version, inputs },
          { id: 'end', name: 'End', kind: 'END', x: 480, y: 0, inputs: { actual: { kind: 'NODE', nodeId: 'component', path: ['actual'] } } }],
        edges: [{ id: 'start-component', source: 'start', target: 'component' }, { id: 'component-end', source: 'component', target: 'end' }]
      } })
      const draft = await api('GET', `/api/engine/flows/${id}`)
      const validation = await post(`/api/engine/flows/${id}/validate`, { revision: draft.revision })
      assert.equal(validation.success, true, `${language} flow validation failed`)
      const { revision, version: flowVersion, documentHash, compiledHash } = validation
      await post(`/api/engine/flows/${id}/publish`, { revision, version: flowVersion, documentHash, compiledHash })
      const published = await api('GET', `/api/engine/flows/${id}/published-contract`)
      assert.equal(published.version, flowVersion, `${language} flow publication version mismatch`)
      const result = await post('/api/engine/execute/debug', { chainName: draft.code, params: { left: 6, right: 7 } })
      assert.equal(result.success, true, `${language} flow execution failed`)
      assert.deepEqual(result.data, { actual: 42 }, `${language} flow execution output mismatch`)
    }
    console.log(`Final image smoke passed: ${image} (${platform}); readiness and published flows executing pinned Groovy and JavaScript versions through Server.`)
  } finally {
    await cleanup(prefix, docker)
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    const prefix = process.env.YICORE_SMOKE_PREFIX
    if (process.argv.includes('--cleanup')) await cleanup(prefix)
    else {
      const descriptor = JSON.parse(await readFile(process.argv[2], 'utf8'))
      await smokeFinalImage({ image: `${descriptor.image}@${descriptor.digest}`, platform: process.env.YICORE_SMOKE_PLATFORM, prefix })
    }
  } catch (error) {
    console.error(error.message)
    process.exitCode = 1
  }
}
