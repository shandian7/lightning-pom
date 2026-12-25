#!/usr/bin/env node
// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, statSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, isAbsolute, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(fileURLToPath(new URL('../', import.meta.url)));
// CI installs the pinned release here (tools/install-gitleaks.sh) because the build images do not carry
// gitleaks. Prefer that copy, then an explicit override, then whatever PATH provides for a developer box.
const local = join(root, 'tools', '.tools', 'bin', process.platform === 'win32' ? 'gitleaks.exe' : 'gitleaks');
const binary = existsSync(local) ? local : (process.env.GITLEAKS_BINARY ?? 'gitleaks');
const args = process.argv.slice(2);
if (args.some((arg) => arg !== '--no-git')) {
  console.error('usage: node tools/gitleaks-scan.mjs [--no-git]');
  process.exit(2);
}

const allowed = new Map();
for (const line of readFileSync(join(root, 'tools/gitleaks-test-secrets.sha256'), 'utf8').split(/\r?\n/)) {
  if (!line.trim()) continue;
  const match = /^([0-9a-f]{64})  (.+)$/.exec(line);
  if (!match) throw new Error('malformed gitleaks test-secret allowlist entry');
  allowed.set(match[2], match[1]);
}

const temp = mkdtempSync(join(tmpdir(), 'lightningpom-gitleaks-'));
try {
  let source = root;
  const scanArgs = ['detect', '--source', source];
  if (args.includes('--no-git')) {
    const exported = join(temp, 'tree');
    const listed = spawnSync('git', ['ls-files', '-z', '--cached', '--others', '--exclude-standard'], {
      cwd: root,
      encoding: 'utf8',
    });
    if (listed.status !== 0) throw new Error(listed.stderr || 'git ls-files failed');
    for (const path of listed.stdout.split('\0').filter(Boolean)) {
      const from = join(root, path);
      if (!existsSync(from) || !statSync(from).isFile()) continue;
      const to = join(exported, path);
      mkdirSync(dirname(to), { recursive: true });
      copyFileSync(from, to);
    }
    source = exported;
    scanArgs[2] = source;
    scanArgs.push('--no-git');
  } else {
    scanArgs.push('--log-opts=--all');
  }

  const report = join(temp, 'report.json');
  const scanned = spawnSync(
    binary,
    [...scanArgs, '--no-banner', '--report-format', 'json', '--report-path', report],
    { cwd: source, encoding: 'utf8' },
  );
  if (scanned.error) throw scanned.error;
  if (scanned.status > 1) {
    process.stderr.write(scanned.stderr || scanned.stdout || 'gitleaks failed\n');
    process.exitCode = 2;
  } else {
    const findings = existsSync(report) && statSync(report).size > 0 ? JSON.parse(readFileSync(report, 'utf8')) : [];
    const unapproved = [];
    let approved = 0;
    for (const finding of findings) {
      const file = args.includes('--no-git') && isAbsolute(finding.File)
        ? relative(source, finding.File).split('\\').join('/')
        : finding.File;
      const label = `${file}:${finding.RuleID}:${finding.StartLine}`;
      const digest = createHash('sha256').update(finding.Secret).digest('hex');
      if (allowed.get(label) === digest) {
        approved += 1;
      } else {
        unapproved.push({ RuleID: finding.RuleID, File: file, StartLine: finding.StartLine });
      }
    }
    console.log(`gitleaks: ${findings.length} finding(s), ${approved} approved test-only, ${unapproved.length} unapproved`);
    for (const finding of unapproved) {
      console.error(`unapproved: ${finding.File}:${finding.StartLine} (${finding.RuleID})`);
    }
    if (unapproved.length > 0) process.exitCode = 1;
  }
} catch (error) {
  console.error(error instanceof Error ? error.message : String(error));
  process.exitCode = 2;
} finally {
  rmSync(temp, { recursive: true, force: true });
}
