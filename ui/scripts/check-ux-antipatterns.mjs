#!/usr/bin/env node
// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * UX anti-pattern gate: the console must not ask an operator to type an internal id, and must not print
 * a raw id or an internal enum key where a readable name belongs. The rules below are deliberately
 * conservative - each one names the shape it recognises and the sentence it prints - because a gate
 * that fires on prose is a gate people learn to skip.
 *
 * There are two kinds of residue:
 *
 *  - `// ux-allow UX00x: reason` at the site itself. This is the normal escape hatch: the reason lives
 *    next to the code that needs it, and the marker is visible in review.
 *  - `scripts/ux-baseline.json` used to hold the unfixed legacy list from the first pass. It is gone now
 *    that the last entry closed: a missing file means an empty list, which is what makes this gate zero
 *    tolerance. Should debt ever need listing again, entries are keyed by (file, rule, field) only -
 *    never by line or by the exact source text - so formatting a file does not make it drift.
 *
 * Run `node scripts/check-ux-antipatterns.mjs --write-baseline` after a deliberate, reviewed reduction
 * of the list. Never regenerate it to make a new offender disappear.
 */
import { existsSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

const UI_ROOT = fileURLToPath(new URL('..', import.meta.url));
const SRC = join(UI_ROOT, 'src');
const BASELINE_PATH = join(UI_ROOT, 'scripts', 'ux-baseline.json');
const WRITE_BASELINE = process.argv.includes('--write-baseline');

/**
 * Deliberate exceptions that are not "unfixed legacy". A new site needs an inline `ux-allow` instead
 * of an entry here; this list is only for shapes that are correct by definition (a public client id,
 * a destructive confirmation echo) and that a regex cannot tell apart from the anti-pattern.
 */
const ALLOW = [
  {
    file: 'src/screens/system/McpClientsCard.tsx',
    rule: 'UX003',
    field: 'clientId',
    reason: 'the OAuth client id is a public identifier chosen by the operator',
  },
  {
    file: 'src/screens/system/McpClientsCard.tsx',
    rule: 'UX004',
    field: 'clientId',
    reason: 'the OAuth client id is a public identifier chosen by the operator',
  },
  {
    file: 'src/screens/agents/docker/SwarmClusterDialog.tsx',
    rule: 'UX003',
    field: 'confirmSwarmId',
    reason: 'destructive confirmation echo, deliberately typed back',
  },
  {
    file: 'src/screens/agents/docker/SwarmNodeDialogs.tsx',
    rule: 'UX003',
    field: 'confirmNodeId',
    reason: 'destructive confirmation echo, deliberately typed back',
  },
  {
    file: 'src/screens/builds/RollbackModal.tsx',
    rule: 'UX003',
    field: 'confirmTargetId',
    reason: 'destructive confirmation echo, deliberately typed back',
  },
  {
    file: 'src/screens/builds/RollbackModal.tsx',
    rule: 'UX003',
    field: 'targetId',
    reason: 'destructive confirmation echo, deliberately typed back',
  },
];

// i18n sentences that tell an operator to type or copy an internal identifier. The qualifier matters:
// a bare "ID" column label is not this rule's business.
const I18N_ID_HINT =
  /(\buser\s+id\b|\baccount\s+id\b|\btenant\s+id\b|\bagent\s+id\b|\basset\s+id\b|\broot\s+id\b|\bcontainer\s+id\b|\bdefinition\s+id\b|\buuid\b|账号\s*id|租户\s*id|资产\s*id|执行根\s*id|根目录\s*id|容器\s*id|定义\s*id|节点\s*id|成员\s*id|member\s+id|逗号分隔|comma[-\s]separated|--execRoots|每行[^\n]*(资产\s*id|uuid))/i;

const MESSAGE_ENTRY =
  /^\s*'([^']+)'\s*:\s*((?:'(?:[^'\\]|\\.)*'|"(?:[^"\\]|\\.)*"|`(?:[^`\\]|\\.)*`)(?:\s*\+\s*(?:'(?:[^'\\]|\\.)*'|"(?:[^"\\]|\\.)*"|`(?:[^`\\]|\\.)*`))*)/gm;

const SPLIT_COMMA = /([A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)*)\.split\(\s*['"]\s*,\s*['"]\s*\)/g;

const FORM_ITEM = /<Form\.Item\b([^>]*)>([\s\S]*?)<\/Form\.Item>/g;
const INPUT_VALUE = /<Input(?!\.Search)\b([^>]*?)value=\{\s*([A-Za-z_$][\w$.]*)\s*\}/g;
const DATA_INDEX = /dataIndex:\s*(['"])([^'"]+)\1/g;
const CODE_ID_TEXT =
  /<Typography\.Text\b[^>]*\bcode\b[^>]*>\s*\{([^}]+)\}\s*<\/Typography\.Text>/g;
const DESCRIPTIONS_ID_CHILD =
  /children:\s*([A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)*\.(?:id|.*Id))\b(?!\s*(?:&&|\?))/g;

const ID_FIELD =
  /^(id|.*Id|.*Ids|createdBy|updatedBy|requestedBy|decidedBy|actor|tenantId|subjectId|approverId|approverIds)$/;
const ENUM_FIELD =
  /^(action|type|kind|role|direction|scope|subjectType|authType|restartPolicy|status|state)$/;
const GOOD_RENDER =
  /(IdentifierText|ActorName|agentName\s*\(|definitionName\s*\(|repositoryById|EnumTag|enumLabel\s*\(|statusTag\s*\(|PipelineStatusTag|actionLabel\s*\(|tenantDisplayName|when\s*\(|humanSize\s*\(|\bt\s*\()/;
const RAW_RENDER =
  /(Typography\.Text[^>]*\bcode\b|idCell\s*\(|\.slice\(\s*0\s*,|(?<!=)\{\s*(?:value|id|status|state|type|kind|action|role|direction|scope)\s*\}|=>\s*(?:value|id|status|state|type|kind|action|role|direction|scope)\b)/;
const DOTTED_ID = /^[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)*\.(?:id|.*Id)$/;

const RULES = {
  UX001: 'the sentence asks the operator to type or copy an internal id',
  UX002: 'a comma-separated string is split into a multi-value field',
  UX003: 'an id-shaped field uses a text input instead of an entity selector',
  UX004: 'a table column prints an internal id without a readable name',
  UX005: 'a table column prints an internal enum key without a readable label',
  UX006: 'an id is printed as primary text outside a table',
  UX007: 'a multi-value entity field is a free-text area',
};

const offenders = [];

function walk(dir) {
  for (const entry of readdirSync(dir)) {
    if (entry === 'node_modules' || entry === 'dist' || entry === 'coverage') {
      continue;
    }
    const full = join(dir, entry);
    if (statSync(full).isDirectory()) {
      walk(full);
      continue;
    }
    const rel = relative(UI_ROOT, full).replaceAll('\\', '/');
    if (rel.endsWith('.test.ts') || rel.endsWith('.test.tsx')) {
      continue;
    }
    if (rel === 'src/api/api-contract.generated.ts') {
      continue;
    }
    const isI18n = /\/i18n\/(?:[^/]+\/)?messages-[^/]+\.ts$/.test(rel);
    const isScreen = /^src\/(screens|components)\/.*\.tsx$/.test(rel);
    if (!isI18n && !isScreen) {
      continue;
    }
    const source = readFileSync(full, 'utf8');
    scan(source, rel);
  }
}

/** The `{ ... }` object that contains `index`, or a bounded window when the braces cannot be balanced. */
function objectAround(source, index) {
  let start = source.lastIndexOf('{', index);
  if (start < 0) {
    return source.slice(index, index + 400);
  }
  let depth = 0;
  let quote = null;
  for (let at = start; at < source.length; at += 1) {
    const char = source[at];
    if (quote !== null) {
      if (char === '\\') {
        at += 1;
      } else if (char === quote) {
        quote = null;
      }
      continue;
    }
    if (char === '"' || char === "'" || char === '`') {
      quote = char;
    } else if (char === '{') {
      depth += 1;
    } else if (char === '}') {
      depth -= 1;
      if (depth === 0) {
        return source.slice(start, at + 1);
      }
    }
  }
  return source.slice(start, index + 400);
}

function fieldNameFromAttributes(attributes) {
  const quoted = /\bname=(?:"([^"]+)"|'([^']+)')/.exec(attributes);
  if (quoted !== null) {
    return quoted[1] ?? quoted[2] ?? null;
  }
  const arrayName = /\bname=\{[^}]*?['"]([^'"]+)['"][^}]*?\}/.exec(attributes);
  if (arrayName !== null) {
    return arrayName[1];
  }
  return null;
}

function lineAt(source, index) {
  const start = source.lastIndexOf('\n', index) + 1;
  const end = source.indexOf('\n', index);
  return source.slice(start, end < 0 ? source.length : end);
}

function inlineAllowed(source, index, rule) {
  const marker = new RegExp(`ux-allow\\s+${rule}\\b`);
  const line = lineAt(source, index);
  if (marker.test(line)) {
    return true;
  }
  const previousStart = source.lastIndexOf('\n', Math.max(0, index - 1));
  const previousEnd = previousStart < 0 ? 0 : previousStart;
  const previous = source.slice(Math.max(0, previousStart - 400), previousEnd);
  return marker.test(previous);
}

function allowed(entry) {
  return ALLOW.some(
    (item) =>
      item.file === entry.file && item.rule === entry.rule && item.field === entry.field,
  );
}

function report(rule, file, field, index, source, detail, context = '') {
  const entry = { rule, file, field: String(field), line: 0, detail };
  if (allowed(entry)) {
    return;
  }
  if (inlineAllowed(source, index, rule)) {
    return;
  }
  if (context !== '' && new RegExp(`ux-allow\\s+${rule}\\b`).test(context)) {
    return;
  }
  entry.line = source.slice(0, index).split('\n').length;
  offenders.push(entry);
}

export function scan(source, file) {
  if (/\/i18n\/(?:[^/]+\/)?messages-[^/]+\.ts$/.test(file)) {
    for (const match of source.matchAll(MESSAGE_ENTRY)) {
      const key = match[1];
      const value = match[2];
      if (I18N_ID_HINT.test(value)) {
        report('UX001', file, key, match.index ?? 0, source, RULES.UX001);
      }
    }
  }

  for (const match of source.matchAll(SPLIT_COMMA)) {
    const expression = match[1];
    const field = expression.split('.').pop() ?? expression;
    report('UX002', file, field, match.index ?? 0, source, RULES.UX002);
  }

  for (const match of source.matchAll(FORM_ITEM)) {
    const attributes = match[1] ?? '';
    const child = match[2] ?? '';
    const name = fieldNameFromAttributes(attributes);
    if (name === null) {
      continue;
    }
    const hasInput = /<Input(?!\.Search)\b/.test(child);
    const hasSelect = /<Select\b/.test(child);
    if (hasInput && !hasSelect && /(?:Id|Ids|UUID)$/.test(name)) {
      report('UX003', file, name, match.index ?? 0, source, RULES.UX003, match[0]);
    }
    if (hasInput && /<Input\.TextArea\b/.test(child) && /(?:secretRefs|.*Ids)$/i.test(name)) {
      report('UX007', file, name, match.index ?? 0, source, RULES.UX007, match[0]);
    }
  }

  for (const match of source.matchAll(INPUT_VALUE)) {
    const expression = match[2] ?? '';
    const field = expression.split('.').pop() ?? expression;
    if (/(?:Id|Ids)$/.test(field)) {
      report('UX003', file, field, match.index ?? 0, source, RULES.UX003);
    }
  }

  // A `dataIndex` also appears in chart configs and other non-table shapes; only judge files that
  // actually build an antd table, or the gate starts arguing with chart data.
  const tableFile = /(TableProps|<Table\b|ReadableTable)/.test(source);
  if (tableFile) {
    for (const match of source.matchAll(DATA_INDEX)) {
      const field = match[2] ?? '';
      const object = objectAround(source, match.index ?? 0);
      const renderMatch = /\brender\s*:\s*([\s\S]*)$/.exec(object);
      // `${value}` inside a template literal is interpolation, not a raw cell render.
      const body = (renderMatch?.[1] ?? '').replace(/\$\{[^}]*\}/g, '');
      if (ID_FIELD.test(field)) {
        const readable = renderMatch !== null && GOOD_RENDER.test(body) && !RAW_RENDER.test(body);
        if (!readable) {
          report('UX004', file, field, match.index ?? 0, source, RULES.UX004, object);
        }
      }
      if (ENUM_FIELD.test(field)) {
        const readable = renderMatch !== null && GOOD_RENDER.test(body) && !RAW_RENDER.test(body);
        if (!readable) {
          report('UX005', file, field, match.index ?? 0, source, RULES.UX005, object);
        }
      }
    }
  }

  for (const match of source.matchAll(CODE_ID_TEXT)) {
    const expression = (match[1] ?? '').trim();
    if (DOTTED_ID.test(expression)) {
      report('UX006', file, expression, match.index ?? 0, source, RULES.UX006);
    }
  }

  for (const match of source.matchAll(DESCRIPTIONS_ID_CHILD)) {
    const expression = match[1] ?? '';
    report('UX006', file, expression, match.index ?? 0, source, RULES.UX006);
  }
}

function fingerprint(entry) {
  return `${entry.file}\u0000${entry.rule}\u0000${entry.field}`;
}

function readBaseline() {
  if (!existsSync(BASELINE_PATH)) {
    return [];
  }
  const parsed = JSON.parse(readFileSync(BASELINE_PATH, 'utf8'));
  if (!Array.isArray(parsed.entries)) {
    throw new Error(`${BASELINE_PATH} has no entries array`);
  }
  return parsed.entries.map((entry) => ({
    file: String(entry.file),
    rule: String(entry.rule),
    field: String(entry.field),
    reason: String(entry.reason ?? 'legacy UX debt'),
  }));
}

function writeBaseline(entries) {
  const unique = new Map();
  for (const entry of entries) {
    unique.set(fingerprint(entry), {
      file: entry.file,
      rule: entry.rule,
      field: entry.field,
      reason: 'legacy UX debt, remove when the site is cleaned up',
    });
  }
  const sorted = [...unique.values()].sort((a, b) => {
    const left = `${a.file}\u0000${a.rule}\u0000${a.field}`;
    const right = `${b.file}\u0000${b.rule}\u0000${b.field}`;
    return left.localeCompare(right);
  });
  writeFileSync(BASELINE_PATH, `${JSON.stringify({ version: 1, entries: sorted }, null, 2)}\n`);
  console.log(`wrote ${sorted.length} baseline entr${sorted.length === 1 ? 'y' : 'ies'}`);
}

export { offenders };

function main() {
  walk(SRC);

  if (WRITE_BASELINE) {
    writeBaseline(offenders);
    process.exit(0);
  }

  const baseline = readBaseline();
  const baselineKeys = new Set(baseline.map(fingerprint));
  const offenderKeys = new Set(offenders.map(fingerprint));
  const fresh = offenders.filter((entry) => !baselineKeys.has(fingerprint(entry)));
  const stale = baseline.filter((entry) => !offenderKeys.has(fingerprint(entry)));

  if (fresh.length > 0) {
    console.error('UX anti-patterns not present in scripts/ux-baseline.json:');
    for (const entry of fresh) {
      console.error(
        `  ${entry.file}:${entry.line}  ${entry.rule}  ${entry.field}  ${entry.detail}`,
      );
    }
    console.error('\nUse an entity selector, IdentifierText or a readable label, or add');
    console.error('`// ux-allow UX00x: reason` at the site when the shape is deliberate.');
  }

  if (stale.length > 0) {
    console.error('Stale scripts/ux-baseline.json entries - the list may only shrink:');
    for (const entry of stale) {
      console.error(`  ${entry.file}  ${entry.rule}  ${entry.field}`);
    }
    console.error('\nRemove these entries (they no longer match an offender).');
  }

  if (fresh.length > 0 || stale.length > 0) {
    process.exit(1);
  }

  console.log(`ux anti-patterns: ${offenders.length} known site(s), no new offenders`);
}

if (process.argv[1] !== undefined && fileURLToPath(import.meta.url) === process.argv[1]) {
  main();
}
