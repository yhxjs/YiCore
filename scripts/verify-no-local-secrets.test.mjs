/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import * as scanner from './verify-no-local-secrets.mjs';

const { findLocalSecrets, scanFiles } = scanner;
const scannerPath = fileURLToPath(new URL('./verify-no-local-secrets.mjs', import.meta.url));

function fixture(t, files) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'yicore-secret-scan-'));
  t.after(() => fs.rmSync(root, { recursive: true, force: true }));
  for (const [name, content] of Object.entries(files)) {
    const absolute = path.join(root, name);
    fs.mkdirSync(path.dirname(absolute), { recursive: true });
    fs.writeFileSync(absolute, content);
  }
  return root;
}

const vendorToken = ['ghp', '_', 'A'.repeat(36)].join('');
const privatePem = ['-----BEGIN ', 'RSA PRIVATE KEY-----\n', 'M'.repeat(80), '\n-----END ', 'RSA PRIVATE KEY-----'].join('');
const credentialUri = ['postgresql://alice:', 'unpublished-password', '@db.example/app'].join('');

test('rejects non-empty secret values', () => {
  assert.deepEqual(
    findLocalSecrets('YICORE_JWT_SECRET=real-value\nYICORE_DB_PASSWORD=\n'),
    ['.env:1:YICORE_JWT_SECRET'],
  );
});

test('allows empty values and environment references', () => {
  assert.deepEqual(
    findLocalSecrets('YICORE_JWT_SECRET=\nYICORE_DB_PASSWORD=${DB_PASSWORD}\n'),
    [],
  );
});

test('requires the entire secret value to be an environment reference', () => {
  assert.deepEqual(findLocalSecrets('DB_PASSWORD=${DB_PASSWORD}leaked\nAPI_KEY="${API_KEY}"\n'),
    ['.env:1:DB_PASSWORD']);
});

test('detects secrets in YAML, JSON, properties, and source constants', () => {
  for (const [file, text] of [
    ['config/application.yml', '  jwt-secret: unpublished-value'],
    ['config/auth.json', JSON.stringify({ apiKey: 'unpublished-value' })],
    ['config/compact.json', JSON.stringify({ username: 'alice', password: 'unpublished-value' })],
    ['config/auth.properties', 'service.password=unpublished-value'],
    ['src/Auth.java', 'private static final String SECRET = "unpublished-value";'],
  ]) {
    assert.equal(findLocalSecrets(text, file).length, 1, file);
  }
});

test('detects multiple secret values in compact JSON configuration', () => {
  assert.deepEqual(findLocalSecrets(JSON.stringify({ password: 'unpublished-value', apiKey: 'unpublished-key' }), 'config/auth.json'),
    ['config/auth.json:1:password', 'config/auth.json:1:apiKey']);
});

test('distinguishes conditional field names from JSON properties in source', () => {
  for (const file of ['src/Trace.java', 'src/trace.ts', 'src/test/TraceTest.java']) {
    const conditional = 'String field = condition ? "secret" : "visible";';
    assert.deepEqual(findLocalSecrets(conditional, file), []);
    assert.deepEqual(findLocalSecrets(conditional.replace('?', '?\n '), file), []);
    const object = JSON.stringify({ nested: { secret: ['unpublished', 'value'].join('-') } });
    assert.deepEqual(findLocalSecrets(`const config = condition ? ${object} : {};`, file), [`${file}:1:secret`]);
    assert.deepEqual(findLocalSecrets(JSON.stringify({ secret: ['unpublished', 'value'].join('-') }, null, 2), file), [`${file}:2:secret`]);
  }
});

test('trace projection field-name fixtures do not block publication', () => {
  const file = 'yicore-engine/src/test/java/com/yicore/engine/service/impl/YcTraceServiceImplTest.java';
  assert.deepEqual(scanner.scanFiles(fileURLToPath(new URL('../', import.meta.url)), [file]), []);
});

test('comment question marks do not hide source credentials or confuse conditional branches', () => {
  const property = JSON.stringify({ secret: ['unpublished', 'value'].join('-') }).slice(1, -1);
  for (const file of ['src/Trace.java', 'src/trace.ts']) {
    assert.deepEqual(findLocalSecrets(`const config = {\n  // Credentials?\n  ${property}\n};`, file), [`${file}:3:secret`]);
    assert.deepEqual(findLocalSecrets(`const config = {\n  /* Credentials?\n  */ ${property}\n};`, file), [`${file}:3:secret`]);
    const conditional = 'condition ? "secret" : "visible";';
    assert.deepEqual(findLocalSecrets(conditional.replace('?', `? // ${property}\n`), file), [`${file}:1:secret`]);
    assert.deepEqual(findLocalSecrets(conditional.replace('?', '? /* choose a field? */'), file), []);
    assert.deepEqual(findLocalSecrets(conditional.replace('?', '? // choose a field?\n'), file), []);
    assert.deepEqual(findLocalSecrets(`const url = "https://example.test"; ${conditional}`, file), []);
  }
  assert.deepEqual(findLocalSecrets(`config = {\n  # Credentials?\n  ${property}\n}`, 'src/config.py'), ['src/config.py:3:secret']);
});

test('detects secrets in YAML lists', () => {
  const value = ['unpublished', 'review-value'].join('-');
  assert.deepEqual(findLocalSecrets(`- password: ${value}`, 'config/auth.yml'), ['config/auth.yml:1:password']);
});

test('detects secrets in YAML flow mappings and allows complete environment references', () => {
  const value = ['unpublished', 'review-value'].join('-');
  assert.deepEqual(findLocalSecrets(`auth: {password: ${value}, token: "${value}"}`, 'config/auth.yml'),
    ['config/auth.yml:1:password', 'config/auth.yml:1:token']);
  assert.deepEqual(findLocalSecrets('auth: {password: ${DB_PASSWORD}, apiKey: "${API_KEY}"}', 'config/auth.yml'), []);
});

test('detects numeric JSON secrets while allowing null configuration values', () => {
  assert.deepEqual(findLocalSecrets(JSON.stringify({ password: 123456 }), 'config/auth.json'),
    ['config/auth.json:1:password']);
  assert.deepEqual(findLocalSecrets(JSON.stringify({ password: null }), 'config/auth.json'), []);
});

test('allows public configuration, empty values, references, and explicit placeholders', () => {
  assert.deepEqual(findLocalSecrets([
    'password: ""', 'jwt-secret: ${JWT_SECRET:?JWT_SECRET is required}',
    'api-key: <redacted>', 'password: YOUR_PASSWORD', 'secret: change-me',
    'token: null', 'host: localhost', 'port: 3306',
    'password: ${PASSWORD:}', 'secret: "${SECRET}" # supplied by the environment',
  ].join('\n'), 'config/application.yml'), []);
});

test('requires complete environment references in YAML flow values', () => {
  assert.deepEqual(findLocalSecrets('auth: {password: ${DB_PASSWORD}, token: ${API_TOKEN:}}', 'config/auth.yml'), []);
  assert.deepEqual(findLocalSecrets('auth: {password: ${DB_PASSWORD}leaked}', 'config/auth.yml'), ['config/auth.yml:1:password']);
  assert.deepEqual(findLocalSecrets('auth: {password: ${DB_PASSWORD}leaked, token: ${API_TOKEN}}', 'config/auth.yml'), ['config/auth.yml:1:password']);
});

test('detects known vendor tokens even in docs and tests', () => {
  for (const file of ['docs/setup.md', 'tests/fixture.ts']) {
    assert.deepEqual(findLocalSecrets(`Example: ${vendorToken}`, file), [`${file}:1:VENDOR_TOKEN`]);
  }
  for (const token of [
    ['github_pat_', 'A'.repeat(82)].join(''),
    ['AKIA', 'A'.repeat(16)].join(''),
    ['xoxb-', '1'.repeat(12), '-', '2'.repeat(12), '-', 'A'.repeat(24)].join(''),
    ['sk_live_', 'A'.repeat(24)].join(''),
    ['sk-proj-', 'A'.repeat(48)].join(''),
  ]) assert.deepEqual(findLocalSecrets(token, 'tests/fixture.md'), ['tests/fixture.md:1:VENDOR_TOKEN']);
});

test('detects complete PEM private keys and leaves certificates and incomplete hints alone', () => {
  assert.deepEqual(findLocalSecrets(`header\n${privatePem}`, 'docs/key.md'), ['docs/key.md:2:PRIVATE_KEY_PEM']);
  assert.deepEqual(findLocalSecrets('placeholder="-----BEGIN PRIVATE KEY-----"', 'src/Form.vue'), []);
  assert.deepEqual(findLocalSecrets(privatePem.replaceAll('RSA PRIVATE KEY', 'CERTIFICATE'), 'public.pem'), []);
  for (const label of ['PRIVATE KEY', 'EC PRIVATE KEY', 'OPENSSH PRIVATE KEY', 'ENCRYPTED PRIVATE KEY']) {
    assert.deepEqual(findLocalSecrets(privatePem.replaceAll('RSA PRIVATE KEY', label), 'tests/key.md'),
      ['tests/key.md:1:PRIVATE_KEY_PEM']);
  }
  assert.deepEqual(findLocalSecrets(privatePem.replaceAll('\n', '\\n'), 'tests/key.ts'), ['tests/key.ts:1:PRIVATE_KEY_PEM']);
});

test('detects traditional encrypted PEM private keys with encryption headers', () => {
  const encryptedPem = privatePem.replace('\n', '\nProc-Type: 4,ENCRYPTED\nDEK-Info: AES-256-CBC,0123456789ABCDEF0123456789ABCDEF\n\n');
  assert.deepEqual(findLocalSecrets(`header\n${encryptedPem}`, 'tests/key.md'), ['tests/key.md:2:PRIVATE_KEY_PEM']);
  assert.deepEqual(findLocalSecrets(encryptedPem.replaceAll('\n', '\\n'), 'tests/key.ts'), ['tests/key.ts:1:PRIVATE_KEY_PEM']);
  assert.deepEqual(findLocalSecrets(encryptedPem.replaceAll('RSA PRIVATE KEY', 'CERTIFICATE'), 'public.pem'), []);
});

test('detects credential URIs but allows placeholders and full environment references', () => {
  assert.deepEqual(findLocalSecrets(`url: ${credentialUri}`, 'docs/setup.md'), ['docs/setup.md:1:CREDENTIAL_URI']);
  assert.deepEqual(findLocalSecrets([
    'url: postgresql://${DB_USER}:${DB_PASSWORD}@db/app',
    'url: redis://localhost:6379',
    'url: mysql://YOUR_USER:YOUR_PASSWORD@localhost/app',
  ].join('\n'), 'config/application.yml'), []);
});

test('allows only known simulated assignments in tests without skipping other leaks', () => {
  assert.deepEqual(findLocalSecrets('const password = \'E2eStrongPass-2026!\'\n', 'tests/auth.spec.ts'), []);
  assert.equal(findLocalSecrets('const password = \'unpublished-value\'\n', 'tests/auth.spec.ts').length, 1);
  assert.equal(findLocalSecrets('password: E2eStrongPass-2026!', 'config/auth.yml').length, 1);
});

test('default scanning finds nested first-party candidates and keeps the root env policy', (t) => {
  const root = fixture(t, {
    '.env': 'YICORE_DB_PASSWORD=unpublished-root-value',
    'server/config/auth.yml': 'password: unpublished-nested-value',
    'docs/sample.md': vendorToken,
    'tests/fixture.ts': `const key = '${vendorToken}'`,
  });
  assert.deepEqual(scanFiles(root).sort(), [
    '.env:1:YICORE_DB_PASSWORD', 'docs/sample.md:1:VENDOR_TOKEN',
    'server/config/auth.yml:1:password', 'tests/fixture.ts:1:VENDOR_TOKEN',
  ]);
});

test('fallback excludes approved local and generated files without excluding tests', (t) => {
  const ignored = [
    '.tmp/mysql/server-key.pem', '.git/objects/key.pem', 'server/target/key.pem',
    'ui/node_modules/key.pem', 'ui/dist/key.pem', 'ui/dist-preview/key.pem',
    'coverage/key.pem', '.idea/key.pem', '.superpowers/key.pem',
    'ui/test-results/key.pem', 'ui/test-results-rerun/key.pem', 'ui/playwright-report/key.pem',
    '.process.json', '.checklist.json', '.plan.md', '.open-source-analysis.md', '.open-source-proposal.md',
    'server/.env', 'server/.env.local', '.env.local', 'ui/.env.production', 'server/.env.development',
    '.impeccable/key.pem', '.codegraph/key.pem', '.xcodemap/key.pem',
    'data/finalization/key.pem', 'server/debug.log', '.DS_Store', 'project.iml',
    'server/.flattened-pom.xml',
  ];
  const root = fixture(t, Object.fromEntries(ignored.map((name) => [name, privatePem])));
  assert.deepEqual(scanFiles(root), []);
});

test('only explicitly published env templates remain fallback publication candidates', (t) => {
  const root = fixture(t, {
    'yicore-ui/.env.development': 'VITE_PORT=8521\nAPI_KEY=unpublished-value',
    'server/.env.example': 'API_KEY=unpublished-value',
  });
  assert.deepEqual(scanFiles(root), ['server/.env.example:1:API_KEY', 'yicore-ui/.env.development:2:API_KEY']);
});

test('Git and fallback both scan env-prefix configuration names without treating them as local env files', (t) => {
  const root = fixture(t, {
    '.env': '', '.envoy.yml': 'password: unpublished-value',
    'server/.environment': 'API_KEY=unpublished-value', '.env.local': privatePem,
  });
  const published = ['.env', '.envoy.yml', 'server/.environment'];
  const gitCandidates = scanner.collectCandidateFiles(root, () => ({ status: 0, stdout: `${published.join('\0')}\0`, stderr: '' }));
  const fallbackCandidates = scanner.collectCandidateFiles(root, () => ({ error: { code: 'ENOENT' }, status: null }));
  assert.deepEqual(fallbackCandidates, published);
  assert.deepEqual(gitCandidates, published);
  assert.deepEqual(scanFiles(root, fallbackCandidates), ['.envoy.yml:1:password', 'server/.environment:1:API_KEY']);
  assert.deepEqual(scanFiles(root, gitCandidates), scanFiles(root, fallbackCandidates));
});

test('does not mistake runtime source expressions or header names for secret literals', () => {
  assert.deepEqual(findLocalSecrets('private_key = serialization.load_der_private_key(private_der)', 'src/demo.py'), []);
  assert.deepEqual(findLocalSecrets('public static final String HEADER_ACCESS_TOKEN = "XXL-JOB-ACCESS-TOKEN";', 'src/Auth.java'), []);
  assert.deepEqual(findLocalSecrets('String escapedPassword = "pass" + "\\\\u0077" + "ord";', 'src/test/AuthTest.java'), []);
});

test('allows workflow references, generated secrets, permissions, and known CI simulation values', () => {
  assert.deepEqual(findLocalSecrets([
    'password: ${{ secrets.GITHUB_TOKEN }}', 'id-token: write',
    'export YICORE_JWT_SECRET="$(openssl rand -hex 32)"',
    'export YICORE_INTERACTION_MASTER_KEY="$(openssl rand -base64 32)"',
    "export YICORE_DEMO_SMS_SECRET=\"$(openssl rand -base64 32 | tr '+/' '-_' | tr -d '=')\"",
    'MYSQL_ROOT_PASSWORD: yicore-ci-password', 'YICORE_DB_PASSWORD: ci-placeholder',
  ].join('\n'), '.github/workflows/ci.yml'), []);
  assert.equal(findLocalSecrets('password: unpublished-value', '.github/workflows/ci.yml').length, 1);
  assert.equal(findLocalSecrets('API_KEY=${{ secrets.API_KEY }}leaked', '.github/workflows/ci.yml').length, 1);
  assert.equal(findLocalSecrets('MYSQL_ROOT_PASSWORD: yicore-ci-password', 'config/auth.yml').length, 1);
  assert.equal(findLocalSecrets('YICORE_DB_PASSWORD: ci-placeholder', '.github/workflows/production.yml').length, 1);
  assert.equal(findLocalSecrets('API_KEY=${{ secrets.API_KEY }}', '.env').length, 1);
  assert.equal(findLocalSecrets('DB_PASSWORD=$(openssl rand -hex 32)', '.env').length, 1);
  assert.equal(findLocalSecrets('DB_PASSWORD=$(openssl rand -base64 32)', '.env').length, 1);
  assert.equal(findLocalSecrets('export TOKEN="$(openssl rand -base64 32)fixed-value"', '.github/workflows/ci.yml').length, 1);
  assert.equal(findLocalSecrets('export TOKEN="$(openssl rand -base64 32; echo fixed-value)"', '.github/workflows/ci.yml').length, 1);
  assert.deepEqual(findLocalSecrets('MYSQL_ROOT_PASSWORD: yicore-release-password', '.github/workflows/release.yml'), []);
  for (const value of ['synthetic-password-xyz', 'SYNTHETIC_PASSWORD_XYZ', 'never-log-this-token']) {
    assert.deepEqual(findLocalSecrets(`String secret = "${value}";`, 'src/test/AuthTest.java'), []);
  }
  assert.deepEqual(findLocalSecrets(JSON.stringify({ 'X-Api-Key': 'key-secret' }), 'src/test/ConfigTest.java'), []);
  assert.equal(findLocalSecrets(JSON.stringify({ 'X-Api-Key': 'key-secret' }), 'config/production.json').length, 1);
});

test('Git candidates include tracked ignored files and use only the read-only listing command', (t) => {
  const root = fixture(t, {
    'target/checked-in.key': privatePem, 'tests/leak.md': vendorToken, '.env': '',
    '.tmp/mysql/tracked.key': privatePem, 'ui/.env.production': 'PASSWORD=unpublished-value',
  });
  const calls = [];
  const candidates = scanner.collectCandidateFiles(root, (command, args, options) => {
    calls.push([command, args, options.cwd]);
    return { status: 0, stdout: 'target/checked-in.key\0tests/leak.md\0.tmp/mysql/tracked.key\0ui/.env.production\0', stderr: '' };
  });
  assert.deepEqual(calls, [['git', ['ls-files', '-z', '--cached', '--others', '--exclude-standard'], root]]);
  assert.equal(scanFiles(root, candidates).length, 4);
});

test('Git collection errors fail closed without reporting command output', (t) => {
  const root = fixture(t, {});
  assert.throws(() => scanner.collectCandidateFiles(root, () => ({
    status: 128, stdout: '', stderr: 'fatal: sensitive-command-output',
  })), { message: 'Unable to list publication candidates.' });
});

test('non-empty sensitive key containers are reported', (t) => {
  const root = fixture(t, { 'config/auth.p12': Buffer.from([0x30, 0x82, 0, 3]), 'empty.pfx': '' });
  assert.deepEqual(scanFiles(root), ['config/auth.p12:1:KEY_CONTAINER']);
});

test('CLI exits nonzero and reports locations without exposing secret values', (t) => {
  const secret = ['cli-', 'unpublished-value'].join('');
  const root = fixture(t, { 'nested/auth.yml': `password: ${secret}`, 'docs/token.md': vendorToken });
  fs.mkdirSync(path.join(root, 'scripts'));
  const fixtureScanner = path.join(root, 'scripts', path.basename(scannerPath));
  fs.copyFileSync(scannerPath, fixtureScanner);
  const result = spawnSync(process.execPath, [fixtureScanner], { encoding: 'utf8' });
  assert.equal(result.status, 1);
  assert.match(result.stderr, /nested\/auth.yml:1:password/);
  assert.match(result.stderr, /docs\/token.md:1:VENDOR_TOKEN/);
  assert.equal((result.stdout + result.stderr).includes(secret), false);
  assert.equal((result.stdout + result.stderr).includes(vendorToken), false);
});
