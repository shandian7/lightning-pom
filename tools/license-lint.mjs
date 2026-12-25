#!/usr/bin/env node
// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/*
 * ADR 0012 P0-1 local license gate. Scans every git-tracked text file for a recognised
 * Apache-2.0 header, or for a REUSE.toml annotation that covers it, and exits non-zero when
 * neither is true. `--apply` inserts the short first-party header into the formats whose
 * comment syntax is declared below; Java is checked too, but Spotless owns its injection so
 * the two surfaces cannot drift on the full Apache block.
 *
 * No external dependency: Node's standard library plus `git ls-files`, which is the same
 * tracked-file source of truth the other tools here use. Exit codes: 0 clean, 1 violations,
 * 2 usage/read failure.
 */
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const COPYRIGHT = 'Copyright 2026 LightningPom contributors';
// Assembled rather than written literally: a literal tag in this file would be read as a
// (malformed) header by REUSE and by this tool's own scanner.
const SPDX_LABEL = 'SPDX-License-Identifier';
const SPDX = `${SPDX_LABEL}: Apache-2.0`;
const APACHE = 'Licensed under the Apache License, Version 2.0';

const args = process.argv.slice(2);
if (args.some((arg) => arg !== '--apply')) {
  console.error('usage: node tools/license-lint.mjs [--apply]');
  process.exit(2);
}
const apply = args.includes('--apply');

/** Longest-first so `.tsx` wins over `.ts` and `.service` is unaffected by generic rules. */
const EXTENSION_STYLES = new Map([
  ['.java', 'java'],
  ['.sh', 'hash'],
  ['.tsx', 'slash'],
  ['.ts', 'slash'],
  ['.mjs', 'slash'],
  ['.js', 'slash'],
  ['.css', 'block'],
  ['.html', 'html'],
  ['.xml', 'html'],
  ['.cmd', 'rem'],
  ['.bat', 'rem'],
  ['.properties', 'hash'],
  ['.service', 'hash'],
  ['.conf', 'hash'],
  ['.rules', 'slash'],
  ['.yml', 'hash'],
  ['.yaml', 'hash'],
  ['.sql', 'dash'],
]);

const EXACT_STYLES = new Map([
  ['Dockerfile', 'hash'],
  ['.env.example', 'hash'],
  ['.dockerignore', 'hash'],
  ['.gitignore', 'hash'],
  ['.gitattributes', 'hash'],
  ['.github/CODEOWNERS', 'hash'],
]);

// Files this tool owns but that are metadata rather than source: the template and the
// inventory itself. They carry no header and need none, and they are named apart so the
// exemption list stays about content rather than exceptions for the gate.
const SELF_EXEMPT = new Set(['REUSE.toml', 'tools/license-header.java.txt']);

function styleFor(path) {
  if (EXACT_STYLES.has(path)) return EXACT_STYLES.get(path);
  const base = path.slice(path.lastIndexOf('/') + 1);
  const dot = base.lastIndexOf('.');
  if (dot <= 0) return null;
  const extension = base.slice(dot);
  return EXTENSION_STYLES.get(extension.toLowerCase()) ?? null;
}

function headerLines(style) {
  switch (style) {
    case 'java':
      return [
        '/*',
        ` * ${COPYRIGHT}`,
        ' *',
        ` * ${APACHE} (the "License");`,
        ' * you may not use this file except in compliance with the License.',
        ' * You may obtain a copy of the License at',
        ' *',
        ' *     http://www.apache.org/licenses/LICENSE-2.0',
        ' *',
        ' * Unless required by applicable law or agreed to in writing, software',
        ' * distributed under the License is distributed on an "AS IS" BASIS,',
        ' * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.',
        ' * See the License for the specific language governing permissions and',
        ' * limitations under the License.',
        ' */',
      ];
    case 'block':
      return ['/*', ` * ${COPYRIGHT}`, ` * ${SPDX}`, ' */'];
    case 'html':
      return ['<!--', `  ${COPYRIGHT}`, `  ${SPDX}`, '-->'];
    case 'hash':
      return [`# ${COPYRIGHT}`, `# ${SPDX}`];
    case 'slash':
      return [`// ${COPYRIGHT}`, `// ${SPDX}`];
    case 'dash':
      return [`-- ${COPYRIGHT}`, `-- ${SPDX}`];
    case 'rem':
      return [`rem ${COPYRIGHT}`, `rem ${SPDX}`];
    default:
      throw new Error(`no header style for ${style}`);
  }
}

function hasHeader(text, style) {
  const head = text.split(/\r?\n/).slice(0, 30).join('\n');
  if (style === 'java') {
    return head.includes(COPYRIGHT) && head.includes(APACHE);
  }
  return head.includes(COPYRIGHT) && head.includes(SPDX);
}

/**
 * Inserts the header below any shebang, `@echo off`, XML declaration or doctype, keeping the
 * preamble byte-for-byte where the format requires it on line one. CRLF files keep CRLF.
 */
function applyHeader(text, style) {
  const eol = text.includes('\r\n') ? '\r\n' : '\n';
  const lines = text.replace(/\r\n/g, '\n').split('\n');
  let insertAt = 0;
  if (lines[0] && lines[0].startsWith('#!')) {
    insertAt = 1;
  } else if (/^#\s*syntax=/.test(lines[0] ?? '')) {
    // A Dockerfile parser directive must stay on line one.
    insertAt = 1;
  } else if (style === 'rem' && lines[0] && /^@echo off\b/i.test(lines[0])) {
    insertAt = 1;
  } else if (style === 'html' && lines[0]) {
    if (/^<\?xml\b/.test(lines[0]) || /^<!doctype\b/i.test(lines[0])) insertAt = 1;
  }
  lines.splice(insertAt, 0, ...headerLines(style), '');
  return lines.join(eol);
}

function globToRegExp(glob) {
  let out = '^';
  for (let i = 0; i < glob.length; i++) {
    const char = glob[i];
    if (char === '*') {
      if (glob[i + 1] === '*') {
        if (glob[i + 2] === '/') {
          out += '(?:.*/)?';
          i += 2;
        } else {
          out += '.*';
          i += 1;
        }
      } else {
        out += '[^/]*';
      }
    } else if (char === '?') {
      out += '[^/]';
    } else if (char === '[') {
      const end = glob.indexOf(']', i + 1);
      if (end === -1) {
        out += '\\[';
      } else {
        out += glob.slice(i, end + 1);
        i = end;
      }
    } else {
      out += char.replace(/[.+^${}()|[\]\\]/g, '\\$&');
    }
  }
  return new RegExp(out + '$');
}

function parseReuseToml(text) {
  const annotations = [];
  let current = null;
  let collecting = null;
  for (const rawLine of text.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (collecting) {
      collecting += ` ${line}`;
      if (line.includes(']')) {
        pushPaths(current, collecting);
        collecting = null;
      }
      continue;
    }
    if (line === '[[annotations]]') {
      current = { paths: [] };
      annotations.push(current);
      continue;
    }
    if (!current || !line || line.startsWith('#')) continue;
    const match = /^path\s*=\s*(.+)$/.exec(line);
    if (!match) continue;
    const value = match[1];
    if (value.startsWith('[') && !value.includes(']')) {
      collecting = value;
      continue;
    }
    pushPaths(current, value);
  }
  if (collecting) throw new Error('unterminated path array in REUSE.toml');
  return annotations;
}

function pushPaths(annotation, value) {
  const single = /^"([^"]*)"$/.exec(value);
  if (single) {
    annotation.paths.push(single[1]);
    return;
  }
  const array = /^\[([^\]]*)\]$/.exec(value.trim());
  if (array) {
    for (const entry of array[1].split(',')) {
      const quoted = /^\s*"([^"]*)"\s*$/.exec(entry);
      if (quoted) annotation.paths.push(quoted[1]);
    }
  }
}

function loadExemptions() {
  const file = join(root, 'REUSE.toml');
  if (!existsSync(file)) return [];
  return parseReuseToml(readFileSync(file, 'utf8'))
    .flatMap((annotation) => annotation.paths)
    .map((glob) => ({ glob, regexp: globToRegExp(glob) }));
}

function trackedFiles() {
  const listed = spawnSync('git', ['ls-files', '-z'], { cwd: root, encoding: 'utf8' });
  if (listed.status !== 0) {
    throw new Error(listed.stderr || 'git ls-files failed');
  }
  return listed.stdout.split('\0').filter(Boolean);
}

function main() {
  const exemptions = loadExemptions();
  let scanned = 0;
  let headed = 0;
  let exempt = 0;
  const violations = [];
  const applied = [];

  for (const path of trackedFiles()) {
    const absolute = join(root, path);
    if (!existsSync(absolute)) continue;
    let content;
    try {
      content = readFileSync(absolute);
    } catch {
      continue;
    }
    scanned++;
    if (SELF_EXEMPT.has(path)) {
      exempt++;
      continue;
    }
    const covering = exemptions.find((entry) => entry.regexp.test(path));
    if (covering) {
      exempt++;
      continue;
    }
    // A NUL byte in the first 8 KiB means the scanner cannot read a comment header into a
    // binary; such a file must be covered by an annotation instead.
    const sample = content.subarray(0, 8192);
    if (sample.includes(0)) {
      violations.push(`${path}: binary file is not covered by REUSE.toml`);
      continue;
    }
    const style = styleFor(path);
    if (!style) {
      violations.push(`${path}: no header style is defined for this format`);
      continue;
    }
    const text = content.toString('utf8');
    if (hasHeader(text, style)) {
      headed++;
      continue;
    }
    if (apply) {
      const updated = applyHeader(text, style);
      if (!hasHeader(updated, style)) {
        violations.push(`${path}: --apply produced a file without a recognisable header`);
        continue;
      }
      writeFileSync(absolute, updated);
      applied.push(path);
      headed++;
    } else {
      violations.push(`${path}: missing ${style} header`);
    }
  }

  console.log(
    `[license] scanned=${scanned} headed=${headed} exempt=${exempt} violations=${violations.length}` +
      (applied.length ? ` applied=${applied.length}` : ''),
  );
  for (const violation of violations) {
    console.error(`  ${violation}`);
  }
  if (violations.length > 0) process.exit(1);
}

try {
  main();
} catch (error) {
  console.error(error instanceof Error ? error.message : String(error));
  process.exit(2);
}
