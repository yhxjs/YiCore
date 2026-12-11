/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import fs from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const SECRET_KEYS = /(?:password|secret|token|master[_-]?key|private[_-]?key|api[_-]?key)$/i;
const SOURCE_FILE = /\.(?:[cm]?js|[cm]?ts|tsx|jsx|vue|java|kt|py)$/i;
const VENDOR_TOKEN = /\b(?:gh[pousr]_[A-Za-z0-9]{36,}|github_pat_[A-Za-z0-9_]{22,}|(?:AKIA|ASIA)[A-Z0-9]{16}|xox[baprs]-[A-Za-z0-9-]{20,}|sk_live_[A-Za-z0-9]{16,}|sk-(?:proj-|svcacct-)?[A-Za-z0-9_-]{20,})\b/;
const LOCAL_DIRECTORIES = /^(?:\.git|\.tmp|node_modules|target|dist(?:-.*)?|coverage|\.idea|\.superpowers|\.impeccable|\.codegraph|\.xcodemap|test-results(?:-.*)?|playwright-report)$/;
const PROCESS_FILES = new Set(['.process.json', '.checklist.json', '.plan.md', '.open-source-analysis.md', '.open-source-proposal.md', '.DS_Store', '.flattened-pom.xml']);
const SIMULATED_TEST_VALUES = new Set([
  'secret', 'secret1', 'strong-password-123', 'E2eStrongPass-2026!',
  'AdminPassword!2026', 'NewAdminPassword!2026',
  'unit-test-secret-for-hs256-at-least-32-bytes', 'never-log-this-password', 'never-log-this-token',
  'synthetic-password-xyz', 'SYNTHETIC_PASSWORD_XYZ', 'key-secret',
]);

function isPlaceholder(value) {
  return !value || /^\$\{[A-Za-z_][A-Za-z0-9_]*(?::[^{}]*)?\}$/.test(value)
    || /^\$[A-Za-z_][A-Za-z0-9_]*$/.test(value)
    || /^(?:<[^<>]+>|YOUR_[A-Z0-9_]+|\[REDACTED\]|redacted|change[-_]?me|replace[-_]?me|null|~)$/i.test(value);
}

function assignment(line, fileName) {
  const source = SOURCE_FILE.test(fileName);
  const declaration = line.match(/^\s*(?:(?:private|public|protected|static|final|const|let|var|String)\s+)+([A-Za-z_][\w]*)\s*=\s*(['"].*)$/);
  const config = line.match(/^\s*(?:-\s+)?(?:export\s+)?["']?([A-Za-z_][\w.-]*)["']?\s*[:=]\s*(.*?)\s*$/);
  const match = declaration || config;
  if (!match || !SECRET_KEYS.test(match[1])) return null;
  if (source && /^(?:HEADER|COOKIE)_/i.test(match[1])) return null;
  let value = match[2].trim();
  const quoted = value.match(/^(["'])((?:\\.|(?!\1).)*)\1\s*[,;]?\s*(?:(?:#|\/\/).*)?$/);
  if (source && !quoted) return null;
  value = quoted ? quoted[2] : value.replace(/\s+#.*$/, '').trim();
  return { key: match[1], value };
}

export function findLocalSecrets(text, fileName = '.env') {
  const findings = [];
  const ternarySource = SOURCE_FILE.test(fileName) && !/\.(?:kt|py)$/i.test(fileName);
  // Mask comments only for syntax context; scan the original text for credentials.
  const contextLines = ternarySource ? text.replace(/"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|`(?:\\.|[^`\\])*`|\/\/[^\r\n]*|\/\*[\s\S]*?\*\//g,
    token => token.startsWith('//') || token.startsWith('/*') ? token.replace(/[^\r\n]/g, ' ') : token).split(/\r?\n/) : [];
  const testFile = /(?:^|[/\\])(?:test|tests)(?:[/\\])|(?:\.test|\.spec)\.[cm]?[jt]s$|Test\.java$/i.test(fileName);
  const workflow = /(?:^|[/\\])\.github[/\\]workflows[/\\][^/\\]+\.ya?ml$/.test(fileName);
  const ciWorkflow = /(?:^|[/\\])\.github[/\\]workflows[/\\](?:ci|release)\.yml$/.test(fileName);
  let previous = '';
  for (const [index, line] of text.split(/\r?\n/).entries()) {
    // A ternary branch can resemble a JSON property, including across line breaks.
    const context = contextLines[index] || '';
    const conditionalBranch = (offset) => context[offset] === '"' && (context.slice(0, offset).trimEnd().at(-1) || previous) === '?';
    const quotedProperty = /^\s*"[A-Za-z_][\w.-]*"\s*:/.test(line);
    const assignments = [quotedProperty && conditionalBranch(line.indexOf('"')) ? null : assignment(line, fileName)];
    for (const property of line.matchAll(/"[A-Za-z_][\w.-]*"\s*:\s*(?:"(?:\\.|[^"\\])*"|-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?|true|false|null)/g)) {
      if (conditionalBranch(property.index)) continue;
      assignments.push(assignment(property[0], fileName));
    }
    if (/\.ya?ml$/i.test(fileName)) {
      for (const property of line.matchAll(/(?<!\$)[{,]\s*(["']?[A-Za-z_][\w.-]*["']?\s*:\s*(?:"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|\$\{[^{}]*\}[^,}]*|[^,}]+))/g)) {
        assignments.push(assignment(property[1], fileName));
      }
    }
    for (const match of assignments.filter(Boolean)) {
      const simulated = (testFile && SIMULATED_TEST_VALUES.has(match.value))
        || (workflow && ((ciWorkflow && ['yicore-ci-password', 'yicore-release-password', 'ci-placeholder'].includes(match.value))
          || (match.key === 'id-token' && /^(?:write|read|none)$/.test(match.value))));
      const workflowReference = workflow && (/^\$\{\{\s*(?:secrets|env|vars|github)\.[\w.]+\s*\}\}$/.test(match.value)
        || (/^\s*export\s+/.test(line) && /^\$\(openssl rand -(?:hex|base64) \d+(?: \| tr '\+\/' '-_' \| tr -d '=')?\)$/.test(match.value)));
      if (!isPlaceholder(match.value) && !simulated && !workflowReference) {
        findings.push(`${fileName}:${index + 1}:${match.key}`);
      }
    }
    if (VENDOR_TOKEN.test(line)) findings.push(`${fileName}:${index + 1}:VENDOR_TOKEN`);
    for (const uri of line.matchAll(/\b[a-z][a-z0-9+.-]*:\/\/([^\s/'"@]+):([^\s/'"@]+)@/gi)) {
      if (!isPlaceholder(uri[2])) findings.push(`${fileName}:${index + 1}:CREDENTIAL_URI`);
    }
    previous = context.trimEnd().at(-1) || previous;
  }
  for (const pem of text.matchAll(/-----BEGIN ((?:(?:RSA|EC|DSA|OPENSSH|ENCRYPTED) )?PRIVATE KEY)-----([\s\S]*?)-----END \1-----/g)) {
    const body = pem[2].replace(/\\(?:r\\n|n|r)/g, '\n')
      .replace(/^(?:Proc-Type:\s*4,ENCRYPTED|DEK-Info:\s*[A-Z0-9-]+,[A-Fa-f0-9]+)\s*$/gm, '')
      .replace(/\s/g, '');
    if (/^[A-Za-z0-9+/=]{32,}$/.test(body)) {
      const line = text.slice(0, pem.index).split(/\r?\n/).length;
      findings.push(`${fileName}:${line}:PRIVATE_KEY_PEM`);
    }
  }
  return [...new Set(findings)];
}

export function collectCandidateFiles(root = process.cwd(), runGit = spawnSync) {
  const result = runGit('git', ['ls-files', '-z', '--cached', '--others', '--exclude-standard'], {
    cwd: root, encoding: 'utf8', windowsHide: true, maxBuffer: 16 * 1024 * 1024,
  });
  if (result.status === 0) {
    return [...new Set(['.env', ...result.stdout.split('\0').filter(Boolean)])].sort();
  }
  if (result.error && result.error.code !== 'ENOENT') throw new Error('Unable to list publication candidates.');
  if (!result.error && !/not a git repository/i.test(result.stderr || '')) {
    throw new Error('Unable to list publication candidates.');
  }
  const files = [];
  function walk(relative) {
    for (const entry of fs.readdirSync(path.join(root, relative), { withFileTypes: true })) {
      const file = relative ? `${relative}/${entry.name}` : entry.name;
      if (entry.isDirectory()) {
        if (!LOCAL_DIRECTORIES.test(entry.name) && file !== 'data/finalization') walk(file);
      } else if (entry.isFile() && !PROCESS_FILES.has(entry.name)
        && !/\.(?:log|iml)$/i.test(entry.name)
        && !(/^\.env(?:\.|$)/.test(entry.name) && file !== '.env' && entry.name !== '.env.example'
          && file !== 'yicore-ui/.env.development')) {
        files.push(file);
      }
    }
  }
  walk('');
  return files.sort();
}

export function scanFiles(root = process.cwd(), files = collectCandidateFiles(root)) {
  return files.flatMap((file) => {
    const absolute = path.join(root, file);
    if (!fs.existsSync(absolute)) return [];
    if (!fs.lstatSync(absolute).isFile()) return [];
    const contents = fs.readFileSync(absolute);
    if (/\.(?:p12|pfx|jks|keystore)$/i.test(file) && contents.length) return [`${file}:1:KEY_CONTAINER`];
    return findLocalSecrets(contents.toString('utf8'), file);
  });
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const repositoryRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
  try {
    const findings = scanFiles(repositoryRoot);
    if (findings.length > 0) {
      console.error(`Local secret values found:\n${findings.join('\n')}`);
      process.exitCode = 1;
    } else {
      console.log('No local secret values found.');
    }
  } catch {
    console.error('Unable to scan publication candidates.');
    process.exitCode = 1;
  }
}
