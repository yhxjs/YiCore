/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { readdir, readFile } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'
import path from 'node:path'
import { releaseGateViolations } from './release-gate-policy.mjs'

const repositoryRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const failures = []
const shaPattern = /^[0-9a-f]{40}$/i
const digestPattern = /@sha256:[0-9a-f]{64}$/i
const graalVmRuntime = {
  polyglotVersion: '25.6.5.1',
  image: 'ghcr.io/graalvm/jdk-community:25i6-25.0.5.1-ol10-20261124@sha256:14378bc156a0510cdbab171c814bfc5edf560f3a22bfe3f143f3245527740e04'
}

const compareVersions = (left, right) => {
  const leftParts = left.match(/\d+/g)?.map(Number) ?? []
  const rightParts = right.match(/\d+/g)?.map(Number) ?? []
  const length = Math.max(leftParts.length, rightParts.length)
  for (let index = 0; index < length; index += 1) {
    const difference = (leftParts[index] ?? 0) - (rightParts[index] ?? 0)
    if (difference !== 0) return difference
  }
  return 0
}

const propertyVersion = (source, property) =>
  source.match(new RegExp(`<${property.replaceAll('.', '\\.')}>([^<]+)</${property.replaceAll('.', '\\.')}>`))?.[1]

const requireMinimumVersion = (source, file, property, minimum) => {
  const configured = propertyVersion(source, property)
  if (!configured || compareVersions(configured, minimum) < 0) {
    failures.push(`${relative(file)} ${property} must be at least ${minimum}`)
  }
}

const relative = (file) => path.relative(repositoryRoot, file).replaceAll('\\', '/')

const read = async (file) => {
  try {
    return await readFile(file, 'utf8')
  } catch (error) {
    if (error?.code === 'ENOENT') return null
    throw error
  }
}

const walkFiles = async (directory, extensions) => {
  const entries = await readdir(directory, { withFileTypes: true })
  const files = await Promise.all(entries.map(async (entry) => {
    const file = path.join(directory, entry.name)
    if (entry.isDirectory()) return walkFiles(file, extensions)
    return entry.isFile() && extensions.has(path.extname(entry.name)) ? [file] : []
  }))
  return files.flat()
}

const workflowDirectory = path.join(repositoryRoot, '.github', 'workflows')
const workflowNames = (await readdir(workflowDirectory))
  .filter((name) => /\.ya?ml$/i.test(name))
  .sort()

for (const name of workflowNames) {
  const file = path.join(workflowDirectory, name)
  const lines = (await read(file)).split(/\r?\n/)
  lines.forEach((line, index) => {
    const match = line.match(/^\s*uses:\s*([^\s#]+)/)
    if (!match) return
    const reference = match[1].replace(/^['"]|['"]$/g, '')
    if (reference.startsWith('./')) return
    if (reference.startsWith('docker://')) {
      if (!digestPattern.test(reference)) {
        failures.push(`${relative(file)}:${index + 1} docker action must use an OCI digest: ${reference}`)
      }
      return
    }
    const separator = reference.lastIndexOf('@')
    const revision = separator < 0 ? '' : reference.slice(separator + 1)
    if (!shaPattern.test(revision)) {
      failures.push(`${relative(file)}:${index + 1} action must use a full commit SHA: ${reference}`)
    }
  })
}

const composeFile = path.join(repositoryRoot, 'docker-compose.yml')
const compose = await read(composeFile)
if (compose === null) {
  failures.push('docker-compose.yml is missing')
} else {
  compose.split(/\r?\n/).forEach((line, index) => {
    const match = line.match(/^\s*image:\s*['"]?([^'"\s#]+)['"]?/i)
    if (match && !digestPattern.test(match[1])) {
      failures.push(`${relative(composeFile)}:${index + 1} image must use an OCI digest: ${match[1]}`)
    }
    const portMatch = line.match(/^\s*-\s*["']?([^"'\s]+):(\d+)(?:\/[a-z]+)?["']?\s*$/i)
    if (portMatch && !portMatch[1].startsWith('127.0.0.1:')) {
      failures.push(`${relative(composeFile)}:${index + 1} published port must bind the loopback interface: ${portMatch[1]}:${portMatch[2]}`)
    }
  })
}

for (const name of ['server', 'ui', 'sms-gateway']) {
  const file = path.join(repositoryRoot, name === 'sms-gateway' ? 'examples' : 'docker', name, 'Dockerfile')
  const source = await read(file)
  if (source === null) {
    failures.push(`${relative(file)} is missing`)
    continue
  }
  const baseImages = []
  source.split(/\r?\n/).forEach((line, index) => {
    const match = line.match(/^\s*FROM\s+(?:--platform=\S+\s+)?(\S+)/i)
    if (match && !digestPattern.test(match[1])) {
      failures.push(`${relative(file)}:${index + 1} base image must use an OCI digest: ${match[1]}`)
    }
    if (match) baseImages.push(match[1])
  })
  if (name !== 'ui' && !baseImages.includes(graalVmRuntime.image)) {
    failures.push(`${relative(file)} must use the approved GraalVM runtime: ${graalVmRuntime.image}`)
  }
}

const rootPomFile = path.join(repositoryRoot, 'pom.xml')
const rootPom = await read(rootPomFile)
if (rootPom === null) {
  failures.push(`${relative(rootPomFile)} is missing`)
} else {
  const configuredVersion = rootPom.match(/<graaljs\.version>([^<]+)<\/graaljs\.version>/)?.[1]
  if (configuredVersion !== graalVmRuntime.polyglotVersion) {
    failures.push(`${relative(rootPomFile)} GraalJS version must match the approved GraalVM runtime: ${graalVmRuntime.polyglotVersion}`)
  }
  requireMinimumVersion(rootPom, rootPomFile, 'spring.boot.version', '4.0.8')
  requireMinimumVersion(rootPom, rootPomFile, 'jackson.version', '2.21.7')
  requireMinimumVersion(rootPom, rootPomFile, 'jackson3.version', '3.1.7')
  requireMinimumVersion(rootPom, rootPomFile, 'bouncycastle.version', '1.85.2')
  requireMinimumVersion(rootPom, rootPomFile, 'hutool.version', '5.8.25')
  requireMinimumVersion(rootPom, rootPomFile, 'netty.version', '4.1.136.Final')
  requireMinimumVersion(rootPom, rootPomFile, 'redisson.version', '3.52.0')
  requireMinimumVersion(rootPom, rootPomFile, 'opentelemetry.instrumentation.version', '2.33.0')

  const mysqlVersion = propertyVersion(rootPom, 'mysql.version')
  if (mysqlVersion && compareVersions(mysqlVersion, '8.2.0') < 0) {
    failures.push(`${relative(rootPomFile)} mysql.version must be at least 8.2.0 when explicitly overridden`)
  }

  const nettyBom = rootPom.indexOf('<artifactId>netty-bom</artifactId>')
  const jacksonBom = rootPom.indexOf('<artifactId>jackson-bom</artifactId>')
  const jackson3Bom = rootPom.indexOf('<groupId>tools.jackson</groupId>')
  const springBootBom = rootPom.indexOf('<artifactId>spring-boot-dependencies</artifactId>')
  if (jacksonBom < 0 || springBootBom < 0 || jacksonBom > springBootBom) {
    failures.push(`${relative(rootPomFile)} must import the approved Jackson 2 BOM before the Spring Boot BOM`)
  }
  if (jackson3Bom < 0 || springBootBom < 0 || jackson3Bom > springBootBom) {
    failures.push(`${relative(rootPomFile)} must import the approved Jackson 3 BOM before the Spring Boot BOM`)
  }
  if (nettyBom < 0 || springBootBom < 0 || nettyBom > springBootBom) {
    failures.push(`${relative(rootPomFile)} must import the approved Netty BOM before the Spring Boot BOM`)
  }
  const tomcatBans = [
    'org.springframework.boot:spring-boot-starter-tomcat',
    'org.apache.tomcat.embed:tomcat-embed-core',
    'org.apache.tomcat.embed:tomcat-embed-websocket',
    'org.apache.tomcat.embed:tomcat-embed-jasper'
  ]
  if (!/<artifactId>maven-enforcer-plugin<\/artifactId>/i.test(rootPom) ||
      tomcatBans.some((coordinate) => !rootPom.includes(`<exclude>${coordinate}</exclude>`))) {
    failures.push(`${relative(rootPomFile)} must ban the embedded Tomcat server with Maven Enforcer`)
  }
  if (!/<artifactId>license-maven-plugin<\/artifactId>/i.test(rootPom)
      || !/<goal>check<\/goal>/i.test(rootPom)) {
    failures.push(`${relative(rootPomFile)} must enforce source license headers with license-maven-plugin`)
  }
}

const licensedSourceRoots = [
  ...['yicore-action-archetype', 'yicore-api', 'yicore-common', 'yicore-engine',
    'yicore-job-xxl', 'yicore-runtime', 'yicore-script-api', 'yicore-script-host',
    'yicore-script-worker', 'yicore-server']
    .map((name) => path.join(repositoryRoot, name, 'src'))
    .filter((directory) => directory),
  path.join(repositoryRoot, 'yicore-ui', 'src'),
  path.join(repositoryRoot, 'yicore-ui', 'tests'),
  path.join(repositoryRoot, 'yicore-ui', 'scripts'),
  path.join(repositoryRoot, 'scripts')
]
const missingLicenseHeaders = []
const generatedSourceExclusions = new Set([
  'yicore-ui/src/types/import/auto-imports.d.ts',
  'yicore-ui/src/types/import/components.d.ts'
])
for (const directory of licensedSourceRoots) {
  const sourceFiles = await walkFiles(directory, new Set(['.java', '.ts', '.tsx', '.vue', '.mjs']))
  for (const file of sourceFiles) {
    if (generatedSourceExclusions.has(relative(file))) continue
    const source = await read(file)
    if (!/SPDX-License-Identifier:\s*MIT/.test(source)) missingLicenseHeaders.push(relative(file))
  }
}
if (missingLicenseHeaders.length > 0) {
  const examples = missingLicenseHeaders.slice(0, 10).join(', ')
  failures.push(`${missingLicenseHeaders.length} source file(s) lack the MIT SPDX header; first files: ${examples}`)
}

for (const name of ['yicore-engine', 'yicore-server']) {
  const file = path.join(repositoryRoot, name, 'pom.xml')
  const source = await read(file)
  if (source === null) {
    failures.push(`${relative(file)} is missing`)
    continue
  }
  const dependencyBlocks = source.match(/<dependency>[\s\S]*?<\/dependency>/gi) ?? []
  const webDependencies = dependencyBlocks.filter((dependency) =>
    /<artifactId>spring-boot-starter-webmvc<\/artifactId>/i.test(dependency))
  if (webDependencies.length === 0) {
    failures.push(`${relative(file)} must declare spring-boot-starter-webmvc explicitly`)
  }
  for (const dependency of webDependencies) {
    if (!/<exclusion>[\s\S]*?<groupId>org\.springframework\.boot<\/groupId>[\s\S]*?<artifactId>spring-boot-starter-tomcat<\/artifactId>[\s\S]*?<\/exclusion>/i.test(dependency)) {
      failures.push(`${relative(file)} must exclude spring-boot-starter-tomcat from spring-boot-starter-webmvc`)
    }
  }
  if (name === 'yicore-server' && !/<artifactId>spring-boot-starter-jetty<\/artifactId>/i.test(source)) {
    failures.push(`${relative(file)} must provide spring-boot-starter-jetty`)
  }
}

const ciFile = path.join(workflowDirectory, 'ci.yml')
const ci = await read(ciFile)
if (ci === null) {
  failures.push(`${relative(ciFile)} is missing`)
} else {
  const ciRequirements = [
    ['Maven runtime vulnerability scan', /name:\s*Scan Maven runtime artifacts[\s\S]*?aquasecurity\/trivy-action@[0-9a-f]{40}[\s\S]*?scan-type:\s*["']?rootfs["']?[\s\S]*?scan-ref:\s*target\/security-scan[\s\S]*?vuln-type:\s*["']?library["']?[\s\S]*?exit-code:\s*["']1["'][\s\S]*?severity:\s*["']HIGH,CRITICAL["']/i],
    ['npm High/Critical vulnerability gate', /run:\s*npm audit --audit-level=high/i]
  ]
  for (const [label, pattern] of ciRequirements) {
    if (!pattern.test(ci)) failures.push(`${relative(ciFile)} lacks ${label}`)
  }
}

const releaseFile = path.join(workflowDirectory, 'release.yml')
const release = await read(releaseFile)
if (ci !== null && release !== null) failures.push(...releaseGateViolations(ci, release))
if (release === null) {
  failures.push(`${relative(releaseFile)} is missing`)
} else {
  const releaseRequirements = [
    ['package publication', /docker\/build-push-action@[0-9a-f]{40}[\s\S]*?push:\s*true/i],
    ['SPDX SBOM generation', /anchore\/sbom-action@[0-9a-f]{40}[\s\S]*?format:\s*spdx-json/i],
    ['keyless image signing', /cosign\s+sign\b[\s\S]*?--yes/i],
    ['OIDC permission', /id-token:\s*write/i],
    ['attestation permission', /attestations:\s*write/i],
    ['package permission', /packages:\s*write/i],
    ['GitHub build provenance', /actions\/attest-build-provenance@[0-9a-f]{40}[\s\S]*?push-to-registry:\s*true/i],
    ['GitHub SBOM attestation', /actions\/attest@[0-9a-f]{40}[\s\S]*?sbom-path:\s*\S+[\s\S]*?push-to-registry:\s*true/i],
    ['Maven runtime vulnerability scan', /name:\s*Scan Maven runtime artifacts[\s\S]*?aquasecurity\/trivy-action@[0-9a-f]{40}[\s\S]*?scan-type:\s*["']?rootfs["']?[\s\S]*?scan-ref:\s*target\/security-scan[\s\S]*?vuln-type:\s*["']?library["']?[\s\S]*?exit-code:\s*["']1["'][\s\S]*?severity:\s*["']HIGH,CRITICAL["']/i],
    ['npm High/Critical vulnerability gate', /run:\s*npm audit --audit-level=high/i],
    ['released action example API version',
      /mvn[^\n]*-f examples\/demo-action\/pom\.xml verify -Dyicore\.revision=[^\n]*needs\.version\.outputs\.version/i],
    ['immutable image vulnerability scan', /name:\s*Scan immutable staging image[\s\S]*?aquasecurity\/trivy-action@[0-9a-f]{40}[\s\S]*?image-ref:\s*\$\{\{\s*steps\.image\.outputs\.name\s*\}\}@\$\{\{\s*steps\.build\.outputs\.digest\s*\}\}[\s\S]*?exit-code:\s*["']1["'][\s\S]*?severity:\s*["']HIGH,CRITICAL["']/i]
  ]
  for (const [label, pattern] of releaseRequirements) {
    if (!pattern.test(release)) failures.push(`${relative(releaseFile)} lacks ${label}`)
  }

  const releaseSafetyRequirements = [
    ['manual release default-branch restriction',
      /DEFAULT_BRANCH:\s*\$\{\{\s*github\.event\.repository\.default_branch\s*\}\}\s+run: node scripts\/release-version\.mjs/i],
    ['version-and-component release concurrency',
      /group:\s*release-\$\{\{\s*needs\.version\.outputs\.version\s*\}\}-\$\{\{\s*matrix\.component\s*\}\}/i],
    ['protected release environment', /environment:\s*release/i],
    ['immutable SemVer overwrite refusal',
      /FULL_TAG:\s*\$\{\{\s*fromJSON\(steps\.release-metadata\.outputs\.json\)\.tags\[0\]\s*\}\}[\s\S]*?node scripts\/verify-release-tag\.mjs/i],
    ['staging-only image build',
      /name:\s*Build and push staging image[\s\S]*?tags:\s*\$\{\{\s*steps\.staging-metadata\.outputs\.tags\s*\}\}/i],
    ['post-signing stable-tag promotion',
      /name:\s*Promote verified release tags[\s\S]*?docker buildx imagetools create\s+--prefer-index=false/i]
  ]
  for (const [label, pattern] of releaseSafetyRequirements) {
    if (!pattern.test(release)) failures.push(`${relative(releaseFile)} lacks ${label}`)
  }

  const releaseVersionFile = path.join(repositoryRoot, 'scripts', 'release-version.mjs')
  const releaseVersion = await read(releaseVersionFile)
  if (!/env\.EVENT_NAME === 'workflow_dispatch'[\s\S]*?env\.REF_TYPE !== 'branch' \|\| !env\.DEFAULT_BRANCH \|\| env\.REF_NAME !== env\.DEFAULT_BRANCH[\s\S]*?throw new Error/.test(releaseVersion ?? '')) {
    failures.push(`${relative(releaseVersionFile)} lacks manual release default-branch restriction`)
  }

  const backendVerification = release.match(/^  backend-verify:[\s\S]*?(?=^  [a-z][a-z-]*:|$(?![\s\S]))/m)?.[0] ?? ''
  const integrationRequirements = [
    ['local MySQL integration executable', /apt-get install -y mysql-server[\s\S]*test -x \/usr\/sbin\/mysqld/],
    ['million-row metrics capacity verification', /-Dyicore\.metrics\.capacity=true/],
    ['explicit integration MySQL binary', /-Dyicore\.test\.mysqld=\/usr\/sbin\/mysqld/],
    ['mandatory integration skip guard', /Assert gated integration tests actually ran[\s\S]*surefire-reports\/\*IntegrationTest\.xml[\s\S]*skipped="\[1-9\]/]
  ]
  for (const [label, pattern] of integrationRequirements) {
    if (!pattern.test(backendVerification)) failures.push(`${relative(releaseFile)} lacks ${label}`)
  }

  const promotion = release.indexOf('- name: Promote verified release tags')
  for (const prerequisite of [
    '- name: Scan immutable staging image',
    '- name: Generate SPDX JSON SBOM',
    '- name: Attest build provenance',
    '- name: Attest SBOM',
    '- name: Sign image with GitHub OIDC',
    '- name: Verify immutable SemVer tag identity'
  ]) {
    const prerequisiteIndex = release.indexOf(prerequisite)
    if (promotion < 0 || prerequisiteIndex < 0 || prerequisiteIndex > promotion) {
      failures.push(`${relative(releaseFile)} must complete ${prerequisite.slice(8)} before stable-tag promotion`)
    }
  }
}

const deploymentRunbookRequirements = [
  {
    name: 'docs/deployment-verification-and-rollback.md',
    requirements: [
      ['immutable image digest', /@sha256:/i],
      ['Cosign signature verification', /cosign\s+verify/i],
      ['GitHub OIDC issuer', /https:\/\/token\.actions\.githubusercontent\.com/i],
      ['release workflow identity', /release\.yml/i],
      ['GitHub attestation verification', /gh\s+attestation\s+verify/i],
      ['previous digest recording', /记录[^\n]*上一版本[^\n]*摘要|上一版本[^\n]*摘要[^\n]*记录/i],
      ['application rollback', /应用回滚/i],
      ['database backup restoration', /数据库[^\n]*(?:备份恢复|恢复备份)|备份[^\n]*恢复[^\n]*数据库/i],
      ['immutable Flyway history', /(?:不得|禁止)[^\n]*(?:修改|改写|重写)[^\n]*Flyway[^\n]*(?:历史|迁移)|(?:不得|禁止)[^\n]*Flyway[^\n]*(?:历史|迁移)/i]
    ]
  },
  {
    name: 'docs/deployment-verification-and-rollback_EN.md',
    requirements: [
      ['immutable image digest', /@sha256:/i],
      ['Cosign signature verification', /cosign\s+verify/i],
      ['GitHub OIDC issuer', /https:\/\/token\.actions\.githubusercontent\.com/i],
      ['release workflow identity', /release\.yml/i],
      ['GitHub attestation verification', /gh\s+attestation\s+verify/i],
      ['previous digest recording', /record[^\n]*previous[^\n]*digest|previous[^\n]*digest[^\n]*record/i],
      ['application rollback', /application rollback/i],
      ['database backup restoration', /database[^\n]*(?:backup restoration|restore[^\n]*backup)|restore[^\n]*database[^\n]*backup/i],
      ['immutable Flyway history', /(?:must not|never)[^\n]*(?:edit|modify|rewrite)[^\n]*Flyway[^\n]*(?:history|migration)|(?:must not|never)[^\n]*Flyway[^\n]*(?:history|migration)/i]
    ]
  }
]

for (const runbook of deploymentRunbookRequirements) {
  const file = path.join(repositoryRoot, runbook.name)
  const source = await read(file)
  if (source === null) {
    failures.push(`${runbook.name} is missing`)
    continue
  }
  for (const [label, pattern] of runbook.requirements) {
    if (!pattern.test(source)) failures.push(`${runbook.name} lacks ${label}`)
  }
}

if (failures.length > 0) {
  console.error(`Supply-chain policy failed with ${failures.length} violation(s):`)
  failures.forEach((failure) => console.error(`- ${failure}`))
  process.exitCode = 1
} else {
  console.log(`Supply-chain policy passed for ${workflowNames.length} workflow(s), Compose, and Dockerfiles.`)
}
