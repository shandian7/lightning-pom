#!/usr/bin/env node
// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * Aggregates the per-module PIT mutation reports against tools/pitest-baseline.tsv.
 *
 * PIT's own mutation threshold counts differently across versions and output formats, so the gate
 * reads the mutation XML directly and computes one explicit number: test strength =
 * (killed + timed out) / (total - no coverage), the same ratio PIT prints as "Test strength".
 * A missing report is a failure rather than a skip: the nightly script always runs PIT first, so an
 * absent mutations.xml means the sweep did not produce the evidence it is about to claim.
 */
import { readFileSync, existsSync, appendFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const BASELINE = process.argv[2] ? resolve(process.argv[2]) : join(ROOT, 'tools/pitest-baseline.tsv');
const MUTATION = /<mutation\b[^>]*status=['"]([A-Z_]+)['"]/g;

function readBaseline() {
  const rows = [];
  for (const raw of readFileSync(BASELINE, 'utf8').split(/\r?\n/)) {
    const line = raw.startsWith('\uFEFF') ? raw.slice(1) : raw;
    if (line.trim() === '' || line.trim().startsWith('#')) {
      continue;
    }
    const [scope, module, reading, floor] = line.split('\t').map((part) => part.trim());
    rows.push({ scope, module, reading: Number(reading), floor: Number(floor) });
  }
  return rows;
}

function tally(xml) {
  const counts = {};
  for (const match of xml.matchAll(MUTATION)) {
    counts[match[1]] = (counts[match[1]] ?? 0) + 1;
  }
  const killed = counts.KILLED ?? 0;
  const timedOut = counts.TIMED_OUT ?? 0;
  const noCoverage = counts.NO_COVERAGE ?? 0;
  const total = Object.values(counts).reduce((sum, count) => sum + count, 0);
  const covered = total - noCoverage;
  return {
    total,
    killed,
    timedOut,
    survived: counts.SURVIVED ?? 0,
    noCoverage,
    strength: covered > 0 ? (killed + timedOut) / covered : 0,
  };
}

const rows = [];
const failures = [];
for (const row of readBaseline()) {
  const report = join(ROOT, row.module, 'target/pit-reports/mutations.xml');
  if (!existsSync(report)) {
    failures.push(`${row.scope}: no PIT report at ${row.module}/target/pit-reports/mutations.xml`);
    continue;
  }
  const stats = tally(readFileSync(report, 'utf8'));
  const pass = stats.strength + 1e-9 >= row.floor;
  rows.push({ ...row, ...stats, pass });
  if (!pass) {
    failures.push(
      `${row.scope}: test strength ${(stats.strength * 100).toFixed(2)}% is below floor ${(row.floor * 100).toFixed(2)}%`,
    );
  }
}

const header = 'scope                       module              total  killed  t/o  surv  nocov  strength  floor  result';
const lines = rows.map((row) => {
  const strength = `${(row.strength * 100).toFixed(2)}%`.padStart(8);
  const floor = `${(row.floor * 100).toFixed(2)}%`.padStart(6);
  return `${row.scope.padEnd(27)} ${row.module.padEnd(19)} ${String(row.total).padStart(5)} ${String(row.killed).padStart(7)} ${String(row.timedOut).padStart(4)} ${String(row.survived).padStart(5)} ${String(row.noCoverage).padStart(6)} ${strength} ${floor} ${row.pass ? 'ok' : 'BELOW'}`;
});
console.log(header);
for (const line of lines) {
  console.log(line);
}
if (rows.length > 0) {
  const total = rows.reduce((sum, row) => sum + row.total, 0);
  const killed = rows.reduce((sum, row) => sum + row.killed + row.timedOut, 0);
  const noCoverage = rows.reduce((sum, row) => sum + row.noCoverage, 0);
  const overall = total - noCoverage > 0 ? (killed / (total - noCoverage)) * 100 : 0;
  console.log(`overall: ${total} mutations, ${killed} killed/timed out, ${overall.toFixed(2)}% test strength`);
}

if (process.env.GITHUB_STEP_SUMMARY) {
  const markdown = [
    '## PIT mutation testing',
    '',
    '| scope | module | total | killed | timed out | survived | no coverage | strength | floor | result |',
    '|---|---|---:|---:|---:|---:|---:|---:|---:|---|',
    ...rows.map(
      (row) =>
        `| ${row.scope} | ${row.module} | ${row.total} | ${row.killed} | ${row.timedOut} | ${row.survived} | ${row.noCoverage} | ${(row.strength * 100).toFixed(2)}% | ${(row.floor * 100).toFixed(2)}% | ${row.pass ? 'ok' : 'BELOW'} |`,
    ),
    '',
  ].join('\n');
  appendFileSync(process.env.GITHUB_STEP_SUMMARY, `${markdown}\n`);
}

if (failures.length > 0) {
  console.error('PIT mutation gate failed:');
  for (const failure of failures) {
    console.error(`  ${failure}`);
  }
  process.exit(1);
}
