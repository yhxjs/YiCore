/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join, resolve } from 'node:path'
import { test } from 'node:test'

const digest = `sha256:${'a'.repeat(64)}`
const server = 'ghcr.io/yicore/yicore-server'
const ui = 'ghcr.io/yicore/yicore-ui'
const git = process.platform === 'win32'
  ? spawnSync('where.exe', ['git'], { encoding: 'utf8' }).stdout?.trim().split(/\r?\n/)[0]
  : undefined
const gitBash = git ? resolve(dirname(git), '../bin/bash.exe') : ''
const bash = existsSync(gitBash) ? gitBash : 'bash'

const boundaryStubs = `
cosign() {
  local component=ui
  [[ "\${!#}" == *yicore-server* ]] && component=server
  printf 'cosign:%s\\n' "$component"
  if [[ "$FAIL_STEP" == cosign && "$FAIL_IMAGE" == "$component" ]]; then return 41; fi
  return 0
}
gh() {
  local component=ui stage=sbom
  [[ "$3" == *yicore-server* ]] && component=server
  [[ "\${!#}" == *provenance* ]] && stage=provenance
  printf '%s:%s\\n' "$stage" "$component"
  if [[ "$FAIL_STEP" == "$stage" && "$FAIL_IMAGE" == "$component" ]]; then return 42; fi
  return 0
}
docker() { printf 'docker reached\\n'; }
curl() { printf 'curl reached\\n'; }
`

function runDocument(script, env = {}) {
  const directory = mkdtempSync(join(tmpdir(), 'yicore-deployment-test-'))
  try {
    writeFileSync(join(directory, 'server.previous-image'), `${server}@${digest}\n`)
    writeFileSync(join(directory, 'ui.previous-image'), `${ui}@${digest}\n`)
    return spawnSync(bash, ['--noprofile', '--norc', '-s'], {
      cwd: directory,
      input: `${boundaryStubs}\n${script}`,
      encoding: 'utf8',
      timeout: 15_000,
      env: { ...process.env, SERVER_IMAGE: server, SERVER_DIGEST: digest,
        UI_IMAGE: ui, UI_DIGEST: digest, DEPLOY_RECORD: '.', FAIL_STEP: '', FAIL_IMAGE: '', ...env }
    })
  } finally {
    assert.equal(dirname(directory), resolve(tmpdir()))
    rmSync(directory, { recursive: true, force: true })
  }
}

for (const language of ['', '_EN']) {
  const doc = readFileSync(new URL(`../docs/deployment-verification-and-rollback${language}.md`, import.meta.url), 'utf8')
  const blocks = [...doc.matchAll(/```bash\r?\n([\s\S]*?)```/g)].map(match => match[1])
  const verification = blocks.find(block => block.startsWith('verify_image()'))
  const definition = verification?.match(/^verify_image\(\) \{[\s\S]*?^\}/m)?.[0]
  const rollback = blocks.find(block => block.startsWith('export PREVIOUS_SERVER_REF='))
  assert.ok(definition && rollback, 'the executable verification and rollback examples must exist')

  for (const [step, expected] of [
    ['digest', []], ['cosign', ['cosign:server']],
    ['provenance', ['cosign:server', 'provenance:server']],
    ['sbom', ['cosign:server', 'provenance:server', 'sbom:server']]
  ]) {
    test(`runbook${language}: ${step} failure stops verification even in a conditional`, () => {
      const result = runDocument(`${definition}\nif verify_image "$SERVER_IMAGE" "$SERVER_DIGEST"; then exit 0; else exit $?; fi`, {
        FAIL_STEP: step, FAIL_IMAGE: 'server', SERVER_DIGEST: step === 'digest' ? 'invalid-digest' : digest
      })
      assert.equal(result.error, undefined)
      assert.notEqual(result.status, 0, result.stdout)
      assert.deepEqual(result.stdout.trim().split(/\r?\n/).filter(Boolean), expected)
    })
  }

  for (const [phase, script] of [['deployment', verification], ['rollback', `${definition}\n${rollback}`]]) {
    for (const component of ['server', 'ui']) {
      test(`runbook${language}: ${phase} aborts when ${component} verification fails`, () => {
        const result = runDocument(`${script}\nprintf 'deployment reached\\n'`, { FAIL_STEP: 'cosign', FAIL_IMAGE: component })
        assert.equal(result.error, undefined)
        assert.notEqual(result.status, 0, result.stdout)
        assert.doesNotMatch(result.stdout, /(?:deployment|docker|curl) reached/)
        if (component === 'server') assert.doesNotMatch(result.stdout, /:ui/)
      })
    }
    test(`runbook${language}: ${phase} proceeds after both images pass every check`, () => {
      const result = runDocument(`${script}\nprintf 'deployment reached\\n'`)
      assert.equal(result.error, undefined)
      assert.equal(result.status, 0, result.stderr)
      assert.match(result.stdout, /cosign:server\r?\nprovenance:server\r?\nsbom:server/)
      assert.match(result.stdout, /cosign:ui\r?\nprovenance:ui\r?\nsbom:ui/)
      assert.match(result.stdout, /deployment reached/)
    })
  }
}

const dockerfile = readFileSync(new URL('../docker/ui/Dockerfile', import.meta.url), 'utf8')
const versionCommand = dockerfile.match(/^RUN (npm version .+?)\s*\\?\r?$/m)?.[1]
assert.ok(versionCommand, 'the UI Dockerfile must contain its version injection command')
const npmCli = [
  process.env.npm_execpath,
  join(dirname(process.execPath), 'node_modules/npm/bin/npm-cli.js'),
  resolve(dirname(process.execPath), '../lib/node_modules/npm/bin/npm-cli.js')
].find(candidate => candidate && existsSync(candidate))
assert.ok(npmCli, 'the Node toolchain must include npm')

for (const target of ['0.1.0', '0.2.0']) {
  test(`UI Docker version step accepts target ${target} from package 0.1.0`, () => {
    const directory = mkdtempSync(join(tmpdir(), 'yicore-docker-version-'))
    try {
      writeFileSync(join(directory, 'package.json'), JSON.stringify({ name: 'yicore-version-test', version: '0.1.0' }))
      const command = versionCommand.replace('"${VERSION}"', target)
      const args = command.trim().split(/\s+/)
      assert.equal(args.shift(), 'npm')
      const result = spawnSync(process.execPath, [npmCli, ...args], {
        cwd: directory, encoding: 'utf8', timeout: 15_000,
        env: { ...process.env, npm_config_update_notifier: 'false', npm_config_audit: 'false' }
      })
      assert.equal(result.error, undefined)
      assert.equal(result.status, 0, result.stderr)
      assert.equal(JSON.parse(readFileSync(join(directory, 'package.json'), 'utf8')).version, target)
    } finally {
      assert.equal(dirname(directory), resolve(tmpdir()))
      rmSync(directory, { recursive: true, force: true })
    }
  })
}
