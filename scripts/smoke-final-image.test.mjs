/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { createServer } from 'node:http'
import { once } from 'node:events'
import { access, readFile } from 'node:fs/promises'
import { test } from 'node:test'
import { smokeFinalImage } from './smoke-final-image.mjs'

const image = `ghcr.io/example/yicore-server@sha256:${'a'.repeat(64)}`

for (const phase of ['headers', 'body']) test(`stalled readiness ${phase} reach the deadline and clean up in a standalone process`, () => {
  const script = new URL('./smoke-final-image.mjs', import.meta.url).href
  const result = spawnSync(process.execPath, ['--input-type=module', '--eval', `
    import assert from 'node:assert/strict'
    import { smokeFinalImage } from ${JSON.stringify(script)}
    const image = ${JSON.stringify(image)}
    const removals = []
    const never = () => new Promise(() => {})
    globalThis.fetch = async () => ${JSON.stringify(phase)} === 'headers'
      ? never() : { ok: true, status: 200, json: never }
    const docker = async args => {
      if (args[0] === 'info') return 'amd64'
      if (args[0] === 'image') return JSON.stringify([{ Id: 'local', Architecture: 'amd64' }])
      if (args[0] === 'inspect' && args.includes('--format')) return 'healthy'
      if (args[0] === 'inspect') return JSON.stringify([{ Image: 'local', Config: { Image: image } }])
      if (args[0] === 'port') return '127.0.0.1:12345'
      if (args[0] === 'rm') removals.push(args)
      return ''
    }
    await assert.rejects(smokeFinalImage({ image, platform: 'linux/amd64',
      prefix: 'yicore-smoke-stalled-' + process.pid },
      { docker, attempts: 1, delay: async () => {} }), /final image readiness failed/)
    assert.equal(removals.length, 2)
  `], { encoding: 'utf8', timeout: 15_000, windowsHide: true })
  assert.equal(result.status, 0, result.stderr || `child exited with ${result.status}`)
})

async function fixture(t, { readiness = 'UP', failedLanguage, validate = true, newerValidate = true,
  wrongImage = false, arch = 'amd64', flowOutput = 42, flowValid = true, componentValid = true,
  flowSuccess = true, scriptAdvance = true, wrongPublishedVersion = false, wrongScriptPublication = false } = {}) {
  const calls = [], executed = [], envFiles = [], scripts = new Map(), components = new Map(), flows = new Map()
  const flowVersion = { revision: 3, version: 2, documentHash: 'document-hash', compiledHash: 'compiled-hash' }
  let handlerError
  const server = createServer(async (request, response) => {
    try {
      let body = ''
      for await (const chunk of request) body += chunk
      body = body ? JSON.parse(body) : {}
      calls.push(request.url)
      const url = new URL(request.url, 'http://localhost'), endpoint = url.pathname, segments = endpoint.split('/')
      let data = {}
      if (endpoint.endsWith('/readiness')) {
        response.setHeader('Content-Type', 'application/json')
        response.end(JSON.stringify({ status: readiness }))
        return
      }
      if (endpoint === '/api/auth/init') data = {}
      else if (endpoint === '/api/auth/login') data = { token: 'synthetic-token' }
      else if (endpoint === '/api/engine/script/authoring') {
        assert.equal(body.scriptData, 'return input.left * input.right;')
        const id = `script-${body.language}`
        data = { id, draftVersionNo: 3, sourceHash: 'hash', version: 9 }
        scripts.set(id, { ...body, ...data, published: 0 })
      } else if (endpoint.startsWith('/api/engine/script/authoring/')) {
        const script = scripts.get(segments[5])
        assert.equal(request.method, 'PUT')
        assert.equal(url.searchParams.get('optimisticVersion'), '9')
        assert.equal(body.scriptData, 'return -1;')
        assert.equal(body.language, script.language)
        Object.assign(script, { draftVersionNo: scriptAdvance ? 4 : 3, sourceHash: 'newer-hash' })
        data = script
      } else if (endpoint.startsWith('/api/engine/script/')) {
        const script = scripts.get(segments[4])
        assert.ok(script)
        if (segments[5] === 'validate' || segments[5] === 'publish') {
          assert.deepEqual(body, { id: script.id, versionNo: script.draftVersionNo, sourceHash: script.sourceHash })
          if (segments[5] === 'validate') data = { success: script.draftVersionNo === 3 ? validate : newerValidate }
          else {
            script.published = body.versionNo
            data = { publishedVersionNo: wrongScriptPublication ? body.versionNo - 1 : body.versionNo }
          }
        } else data = script
      } else if (endpoint === '/api/engine/business-components') {
        const node = body.document.nodes.find(n => n.kind === 'SCRIPT')
        assert.ok(node, 'a published component must contain the script node')
        const script = scripts.get(`script-${node.script.language}`)
        assert.equal(script.published, 3)
        assert.deepEqual(node.script, { code: script.scriptCode, version: '3', language: script.language })
        assert.deepEqual(node.inputs, { left: { kind: 'INPUT', path: ['left'] }, right: { kind: 'INPUT', path: ['right'] } })
        assert.deepEqual(body.document.nodes.find(n => n.kind === 'END').inputs.actual, { kind: 'NODE', nodeId: node.id, path: ['result'] })
        assert.equal(node.outputSchema.properties.result.type, 'number')
        const id = `component-${script.language}`
        components.set(id, { ...body, script, published: false })
        data = id
      } else if (endpoint.startsWith('/api/engine/business-components/')) {
        const component = components.get(segments[4])
        assert.ok(component)
        if (segments[5] === 'authoring') data = { revision: 5, rules: { revision: 6 } }
        else if (segments[5] === 'rules' && segments[6] === 'validate') {
          assert.deepEqual(body, { revision: 5 })
          data = { success: componentValid, compiledHash: 'component-hash' }
        } else if (segments[5] === 'publish') {
          assert.deepEqual(body, { revision: 5, implementationHash: 'component-hash' })
          component.published = true
          data = { componentId: segments[4], version: 7, revision: 5 }
        } else assert.fail(`Unexpected component request ${endpoint}`)
      } else if (endpoint === '/api/engine/flows') {
        assert.equal(body.document.documentVersion, '2.0')
        const node = body.document.nodes.find(n => n.kind === 'COMPONENT')
        assert.ok(node, 'the flow must execute a published component')
        const component = [...components.values()].find(c => c.code === node.componentCode)
        assert.equal(component.published, true)
        assert.equal(node.componentVersion, 7)
        assert.deepEqual(node.inputs, { left: { kind: 'INPUT', path: ['left'] }, right: { kind: 'INPUT', path: ['right'] } })
        assert.deepEqual(body.document.nodes.find(n => n.kind === 'END').inputs.actual, { kind: 'NODE', nodeId: node.id, path: ['actual'] })
        const id = `flow-${component.script.language}`
        flows.set(id, { component, code: `generated-${id}`, published: false })
        data = id
      } else if (endpoint.startsWith('/api/engine/flows/')) {
        const flow = flows.get(segments[4])
        assert.ok(flow)
        if (segments[5] === 'validate') {
          assert.deepEqual(body, { revision: 3 })
          data = { ...flowVersion, success: flowValid }
        } else if (segments[5] === 'publish') {
          assert.deepEqual(body, flowVersion)
          flow.published = true
        } else if (segments[5] === 'published-contract') data = { version: wrongPublishedVersion ? 99 : flowVersion.version }
        else data = { id: segments[4], code: flow.code, revision: 3 }
      } else if (endpoint === '/api/engine/execute/debug') {
        const flow = [...flows.values()].find(f => f.code === body.chainName)
        assert.equal(flow.published, true)
        assert.equal(flow.component.script.published, 4, 'latest script must differ from the pinned version')
        assert.deepEqual(body.params, { left: 6, right: 7 })
        executed.push(flow.component.script.language)
        data = { success: flowSuccess && failedLanguage !== flow.component.script.language, data: { actual: flowOutput } }
      } else assert.fail(`Unexpected API request ${endpoint}`)
      response.setHeader('Content-Type', 'application/json')
      response.end(JSON.stringify({ code: 200, data }))
    } catch (error) {
      handlerError = error
      response.writeHead(500).end()
    }
  })
  server.listen(0, '127.0.0.1')
  await once(server, 'listening')
  t.after(() => new Promise(resolve => { server.closeAllConnections(); server.close(resolve) }))
  const commands = []
  const docker = async args => {
    commands.push(args)
    if (args[0] === 'info') return arch
    if (args[0] === 'image') return JSON.stringify([{ Id: 'sha256:local', Architecture: 'amd64' }])
    if (args[0] === 'inspect' && args.includes('--format')) return 'healthy'
    if (args[0] === 'inspect') return JSON.stringify([{ Image: wrongImage ? 'sha256:other' : 'sha256:local', Config: { Image: image } }])
    if (args[0] === 'port') return `127.0.0.1:${server.address().port}`
    assert.notEqual(args[0], 'exec', 'worker execution must pass through the Server API')
    if (args[0] === 'run') {
      const file = args[args.indexOf('--env-file') + 1]
      envFiles.push(file)
      const contents = await readFile(file, 'utf8')
      for (const value of contents.matchAll(/(?:PASSWORD|SECRET|TOKEN)=(.+)/g)) assert.ok(!args.join(' ').includes(value[1]))
    }
    return ''
  }
  const run = async () => {
    try { await smokeFinalImage({ image, platform: 'linux/amd64', prefix: `yicore-smoke-test-${Math.random().toString(16).slice(2)}` }, { docker, attempts: 2, delay: async () => {} }) }
    catch (error) { throw handlerError ?? error }
  }
  const assertCleaned = async () => {
    const removals = commands.filter(args => args[0] === 'rm')
    assert.equal(removals.length, 2)
    assert.ok(removals.every(args => args.includes('-f') && args.includes('-v')), 'cleanup must remove both containers and their anonymous volumes')
    assert.ok(commands.some(args => args[0] === 'network' && args[1] === 'rm'))
    for (const file of envFiles) await assert.rejects(access(file))
  }
  return { run, assertCleaned, calls, executed, commands }
}

test('same digest runs both languages through published flow, component and pinned script versions', async t => {
  const f = await fixture(t)
  await f.run()
  assert.deepEqual(f.executed, ['groovy', 'js'])
  for (const language of f.executed) assert.ok(f.calls.includes(`/api/engine/flows/flow-${language}/publish`))
  assert.equal(f.calls.filter(url => url === '/api/engine/execute/debug').length, 2)
  assert.ok(f.calls.every(url => !url.includes('/chain/') && !url.includes('static-validate')))
  assert.ok(f.commands.filter(args => args[0] === 'pull').every(args => args.includes(image) || args.some(arg => arg.startsWith('mysql:8.0@sha256:'))))
  await f.assertCleaned()
})

test('readiness failure blocks execution and cleans resources and credentials', async t => {
  const f = await fixture(t, { readiness: 'DOWN' })
  await assert.rejects(f.run, /readiness/)
  assert.deepEqual(f.executed, [])
  assert.ok(!f.calls.includes('/api/auth/init'))
  await f.assertCleaned()
})

for (const language of ['groovy', 'js']) test(`${language} server execution failure rejects the gate and still cleans up`, async t => {
  const f = await fixture(t, { failedLanguage: language })
  await assert.rejects(f.run, new RegExp(`${language} flow execution failed`))
  await f.assertCleaned()
})

for (const fault of [{ validate: false }, { newerValidate: false }, { componentValid: false }, { flowValid: false }]) {
  test(`validation failure blocks execution: ${JSON.stringify(fault)}`, async t => {
    const f = await fixture(t, fault)
    await assert.rejects(f.run, /validation/)
    assert.deepEqual(f.executed, [])
    await f.assertCleaned()
  })
}

for (const fault of [{ flowSuccess: false }, { flowOutput: -1 }, { flowOutput: 6 }]) test(`incorrect server result blocks the gate: ${JSON.stringify(fault)}`, async t => {
  const f = await fixture(t, fault)
  await assert.rejects(f.run, /flow execution/)
  await f.assertCleaned()
})

for (const fault of [{ scriptAdvance: false }, { wrongPublishedVersion: true }, { wrongScriptPublication: true }]) test(`version mismatch blocks the gate: ${JSON.stringify(fault)}`, async t => {
  const f = await fixture(t, fault)
  await assert.rejects(f.run, /version/)
  assert.deepEqual(f.executed, [])
  await f.assertCleaned()
})

test('running another local image cannot satisfy the digest gate', async t => {
  const f = await fixture(t, { wrongImage: true })
  await assert.rejects(f.run, /identity/)
  assert.deepEqual(f.executed, [])
  await f.assertCleaned()
})

test('foreign architecture daemon cannot use emulation to satisfy a native gate', async t => {
  const f = await fixture(t, { arch: 'aarch64' })
  await assert.rejects(f.run, /native/)
  assert.ok(!f.commands.some(args => args[0] === 'run'))
})

test('mutable tags are rejected before any Docker call', async () => {
  await assert.rejects(() => smokeFinalImage({ image: 'example:latest', platform: 'linux/amd64', prefix: 'yicore-smoke-test' }), /digest/)
})
