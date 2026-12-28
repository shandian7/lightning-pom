#!/usr/bin/env node
// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * A local agent-session and file-transfer baseline against a running control plane.
 *
 * It asks the API for a one-time enrollment code, starts the packaged `next-agent` jar on loopback, waits until
 * the gateway lists the machine as seen over its WebSocket session, then pushes and pulls a fixed-size file
 * through `POST /api/v1/agents/{id}/files` and `GET /api/v1/agents/{id}/files/content`. The output is the
 * WebSocket handshake time plus p50/p95/p99 of the real chunked file-transfer path, with an optional gate.
 *
 * Usage:
 *   node tools/agent-baseline.mjs --login admin --password '...' --uploads 12 --size-bytes 262144
 */

import { spawn } from 'node:child_process';
import { readdirSync, mkdtempSync, rmSync, existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const FLAGS = new Set(['help']);
const OPTIONS = {
  base: { env: 'LIGHTNINGPOM_AGENT_BASE', fallback: 'http://127.0.0.1:18081' },
  login: { env: 'LIGHTNINGPOM_AGENT_LOGIN', fallback: '' },
  password: { env: 'LIGHTNINGPOM_AGENT_PASSWORD', fallback: '' },
  'agent-jar': { env: 'LIGHTNINGPOM_AGENT_JAR', fallback: '' },
  uploads: { env: 'LIGHTNINGPOM_AGENT_UPLOADS', fallback: '12' },
  'size-bytes': { env: 'LIGHTNINGPOM_AGENT_SIZE_BYTES', fallback: '262144' },
  'connect-timeout-ms': { env: 'LIGHTNINGPOM_AGENT_CONNECT_TIMEOUT_MS', fallback: '30000' },
  'request-timeout-ms': { env: 'LIGHTNINGPOM_AGENT_REQUEST_TIMEOUT_MS', fallback: '20000' },
  'max-upload-p95-ms': { env: 'LIGHTNINGPOM_AGENT_MAX_UPLOAD_P95_MS', fallback: '5000' },
  'max-download-p95-ms': { env: 'LIGHTNINGPOM_AGENT_MAX_DOWNLOAD_P95_MS', fallback: '5000' },
  'max-error-rate': { env: 'LIGHTNINGPOM_AGENT_MAX_ERROR_RATE', fallback: '0' },
};

const args = parseArgs(process.argv.slice(2));
if (args.help) {
  usage();
  process.exit(0);
}

const config = {
  base: String(args.base).replace(/\/+$/, ''),
  login: String(args.login),
  password: String(args.password),
  agentJar: resolveAgentJar(String(args['agent-jar'])),
  uploads: positiveInteger(args.uploads, 'uploads'),
  sizeBytes: positiveInteger(args['size-bytes'], 'size-bytes'),
  connectTimeoutMs: positiveNumber(args['connect-timeout-ms'], 'connect-timeout-ms'),
  requestTimeoutMs: positiveNumber(args['request-timeout-ms'], 'request-timeout-ms'),
  maxUploadP95Ms: positiveNumber(args['max-upload-p95-ms'], 'max-upload-p95-ms'),
  maxDownloadP95Ms: positiveNumber(args['max-download-p95-ms'], 'max-download-p95-ms'),
  maxErrorRate: rate(args['max-error-rate'], 'max-error-rate'),
};
if (!config.login || !config.password) {
  console.error('agent-baseline: --login and --password (or LIGHTNINGPOM_AGENT_LOGIN/PASSWORD) are required');
  process.exit(2);
}
if (!config.agentJar) {
  console.error('agent-baseline: no next-agent jar found; pass --agent-jar or set LIGHTNINGPOM_AGENT_JAR');
  process.exit(2);
}

let jar = new Map();
let csrf = null;
let agent = null;
let agentId = null;
let workDir = null;
const uploads = [];
const downloads = [];
const errors = [];
let connectMillis = null;

try {
  await assertHealthy();
  await signIn();
  csrf = await fetchCsrf();
  await startAgent();
  await runTransfers();
} catch (error) {
  errors.push(error instanceof Error ? error.message : String(error));
} finally {
  await stopAgent();
  const code = verdict();
  process.exit(code);
}

function verdict() {
  const connect = connectMillis ?? 0;
  const uploadP95 = quantile(uploads, 0.95);
  const downloadP95 = quantile(downloads, 0.95);
  const total = uploads.length + downloads.length;
  const errorRate = errors.length / Math.max(1, config.uploads * 2);
  console.log(
    `agent-baseline: uploads=${config.uploads} size=${config.sizeBytes}B connect=${connect.toFixed(1)}ms ` +
      `upload p50=${quantile(uploads, 0.5).toFixed(1)}ms p95=${uploadP95.toFixed(1)}ms p99=${quantile(uploads, 0.99).toFixed(1)}ms ` +
      `download p50=${quantile(downloads, 0.5).toFixed(1)}ms p95=${downloadP95.toFixed(1)}ms p99=${quantile(downloads, 0.99).toFixed(1)}ms ` +
      `errors=${errors.length}`,
  );
  for (const failure of errors.slice(0, 10)) console.error(`agent-baseline: ${failure}`);
  if (errorRate > config.maxErrorRate) {
    console.error(`agent-baseline: error rate ${(errorRate * 100).toFixed(2)}% exceeds limit (${total} ops)`);
    return 1;
  }
  if (uploadP95 > config.maxUploadP95Ms) {
    console.error(`agent-baseline: upload p95 ${uploadP95.toFixed(1)}ms exceeds ${config.maxUploadP95Ms}ms`);
    return 1;
  }
  if (downloadP95 > config.maxDownloadP95Ms) {
    console.error(`agent-baseline: download p95 ${downloadP95.toFixed(1)}ms exceeds ${config.maxDownloadP95Ms}ms`);
    return 1;
  }
  return 0;
}

async function startAgent() {
  const name = `baseline-agent-${Date.now()}`;
  const enrollment = await apiJson('/api/v1/enrollment-codes', {
    method: 'POST',
    body: JSON.stringify({ agentName: name, ttlSeconds: 120 }),
  });
  workDir = mkdtempSync(join(tmpdir(), 'lightningpom-agent-baseline-'));
  const dataDir = join(workDir, 'data');
  const rootDir = join(workDir, 'root');
  rmSync(dataDir, { recursive: true, force: true });
  rmSync(rootDir, { recursive: true, force: true });
  await import('node:fs/promises').then(({ mkdir }) =>
    Promise.all([mkdir(dataDir, { recursive: true }), mkdir(rootDir, { recursive: true })]),
  );
  const server = `${config.base.replace(/^http/, 'ws')}/api/v1/agent/session`;
  const started = performance.now();
  agent = spawn(
    'java',
    [
      '-Xms32m',
      '-Xmx128m',
      '-jar',
      config.agentJar,
      `--server=${server}`,
      `--name=${name}`,
      `--data=${dataDir}`,
      `--code=${enrollment.code}`,
      '--allow-insecure-ws',
      `--fileRoots=baseline=${rootDir}`,
      `--execRoots=work=${rootDir}`,
      '--execPolicy=shadow',
      '--execPolicyShadowUntil=2027-12-31',
    ],
    { stdio: ['ignore', 'pipe', 'pipe'] },
  );
  let log = '';
  agent.stdout.on('data', (chunk) => {
    log = (log + chunk.toString()).slice(-4000);
  });
  agent.stderr.on('data', (chunk) => {
    log = (log + chunk.toString()).slice(-4000);
  });
  const deadline = performance.now() + config.connectTimeoutMs;
  while (performance.now() < deadline) {
    if (agent.exitCode !== null) {
      throw new Error(`agent exited with ${agent.exitCode}: ${log.trim().slice(-500)}`);
    }
    const page = await apiJson('/api/v1/agents?current=1&size=100');
    const found = (page.records ?? []).find((record) => record.name === name);
    if (found && found.lastSeenAtEpochMillis) {
      agentId = found.id;
      connectMillis = performance.now() - started;
      return;
    }
    await sleep(200);
  }
  throw new Error(`agent did not connect within ${config.connectTimeoutMs}ms: ${log.trim().slice(-500)}`);
}

async function runTransfers() {
  const payload = Buffer.alloc(config.sizeBytes, 0x61);
  const rootId = 'baseline';
  for (let index = 0; index < config.uploads; index += 1) {
    const path = `baseline-${index}.bin`;
    const form = new FormData();
    form.append('file', new Blob([payload]), path);
    const started = performance.now();
    try {
      const response = await fetch(
        `${config.base}/api/v1/agents/${agentId}/files?rootId=${rootId}&path=${path}&replace=true`,
        {
          method: 'POST',
          headers: { cookie: cookieHeader(), [csrf.headerName]: csrf.token },
          body: form,
          signal: AbortSignal.timeout(config.requestTimeoutMs),
        },
      );
      const text = await response.text();
      if (!response.ok) throw new Error(`upload answered ${response.status}: ${text.slice(0, 160)}`);
      uploads.push(performance.now() - started);
      const uploaded = JSON.parse(text);
      if (uploaded.sizeBytes !== config.sizeBytes) {
        throw new Error(`upload size ${uploaded.sizeBytes} != ${config.sizeBytes}`);
      }
      const downloadStarted = performance.now();
      const download = await fetch(
        `${config.base}/api/v1/agents/${agentId}/files/content?rootId=${rootId}&path=${path}`,
        { headers: { cookie: cookieHeader() }, signal: AbortSignal.timeout(config.requestTimeoutMs) },
      );
      if (download.status !== 200) throw new Error(`download answered ${download.status}`);
      const bytes = Buffer.from(await download.arrayBuffer());
      if (bytes.length !== config.sizeBytes) {
        throw new Error(`download size ${bytes.length} != ${config.sizeBytes}`);
      }
      downloads.push(performance.now() - downloadStarted);
      await send(
        `/api/v1/agents/${agentId}/files?rootId=${rootId}&path=${path}`,
        { method: 'DELETE', headers: { [csrf.headerName]: csrf.token } },
      ).catch(() => {});
    } catch (error) {
      errors.push(`transfer#${index}: ${error instanceof Error ? error.message : error}`);
    }
  }
}

async function stopAgent() {
  if (agent && agent.exitCode === null) {
    agent.kill('SIGTERM');
    const deadline = performance.now() + 5000;
    while (agent.exitCode === null && performance.now() < deadline) await sleep(100);
    if (agent.exitCode === null) agent.kill('SIGKILL');
  }
  if (agentId && csrf) {
    await apiJson(`/api/v1/agents/${agentId}`, { method: 'DELETE' }).catch(() => {});
  }
  if (workDir) {
    rmSync(workDir, { recursive: true, force: true });
  }
}

async function signIn() {
  const initial = await fetchCsrf();
  const response = await send('/api/v1/login', {
    method: 'POST',
    headers: { 'content-type': 'application/json', [initial.headerName]: initial.token },
    body: JSON.stringify({ loginName: config.login, password: config.password }),
  });
  if (response.status !== 200) throw new Error(`login answered ${response.status}`);
  await response.arrayBuffer();
}

async function fetchCsrf() {
  const response = await send('/api/v1/csrf', {});
  if (response.status !== 200) throw new Error(`CSRF handshake answered ${response.status}`);
  return response.json();
}

async function apiJson(path, init = {}) {
  const headers = { accept: 'application/json', ...(init.headers ?? {}) };
  if (init.body !== undefined) headers['content-type'] = 'application/json';
  if (init.method && init.method !== 'GET' && csrf) headers[csrf.headerName] = csrf.token;
  const response = await send(path, { ...init, headers });
  const text = await response.text();
  if (!response.ok) throw new Error(`${init.method ?? 'GET'} ${path} answered ${response.status}: ${text.slice(0, 200)}`);
  return text ? JSON.parse(text) : {};
}

async function send(path, init) {
  const headers = new Headers(init.headers);
  if (jar.size > 0) headers.set('cookie', cookieHeader());
  const response = await fetch(`${config.base}${path}`, {
    ...init,
    headers,
    redirect: 'manual',
    signal: AbortSignal.timeout(config.requestTimeoutMs),
  });
  storeCookies(response);
  return response;
}

function cookieHeader() {
  return [...jar.entries()].map(([name, value]) => `${name}=${value}`).join('; ');
}

function storeCookies(response) {
  const values =
    typeof response.headers.getSetCookie === 'function'
      ? response.headers.getSetCookie()
      : (response.headers.get('set-cookie') ?? '').split(/,(?=[^;]+?=)/);
  for (const header of values) {
    if (!header) continue;
    const pair = header.split(';', 1)[0];
    const separator = pair.indexOf('=');
    if (separator <= 0) continue;
    const name = pair.slice(0, separator).trim();
    const value = pair.slice(separator + 1).trim();
    if (value === '' || /max-age=0/i.test(header)) jar.delete(name);
    else jar.set(name, value);
  }
}

async function assertHealthy() {
  const response = await fetch(`${config.base}/actuator/health`, {
    signal: AbortSignal.timeout(config.requestTimeoutMs),
  });
  if (response.status !== 200) throw new Error(`health probe answered ${response.status}`);
  const body = await response.json();
  if (body.status !== 'UP') throw new Error(`health probe reported ${body.status}`);
}

function resolveAgentJar(configured) {
  if (configured) return configured;
  const dir = 'next-agent/target';
  if (!existsSync(dir)) return '';
  const jar = readdirSync(dir)
    .filter((name) => name.startsWith('next-agent-') && name.endsWith('.jar'))
    .sort()
    .at(-1);
  return jar ? join(dir, jar) : '';
}

function quantile(values, fraction) {
  if (values.length === 0) return 0;
  const sorted = [...values].sort((left, right) => left - right);
  const index = Math.min(sorted.length - 1, Math.max(0, Math.ceil(fraction * sorted.length) - 1));
  return sorted[index];
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function parseArgs(argv) {
  const parsed = {};
  for (let index = 0; index < argv.length; index += 1) {
    const token = argv[index];
    if (!token.startsWith('--')) {
      console.error(`agent-baseline: unexpected argument ${token}`);
      usage();
      process.exit(2);
    }
    const name = token.slice(2);
    if (FLAGS.has(name)) {
      parsed[name] = true;
      continue;
    }
    if (!(name in OPTIONS)) {
      console.error(`agent-baseline: unknown option --${name}`);
      usage();
      process.exit(2);
    }
    const value = argv[index + 1];
    if (value === undefined || value.startsWith('--')) {
      console.error(`agent-baseline: --${name} needs a value`);
      process.exit(2);
    }
    parsed[name] = value;
    index += 1;
  }
  for (const [name, option] of Object.entries(OPTIONS)) {
    if (parsed[name] === undefined) parsed[name] = process.env[option.env] ?? option.fallback;
  }
  return parsed;
}

function usage() {
  console.log('usage: node tools/agent-baseline.mjs [options]');
  for (const [name, option] of Object.entries(OPTIONS)) {
    console.log(`  --${name}  (default ${option.fallback || '(required)'}; env ${option.env})`);
  }
}

function positiveNumber(value, name) {
  const number = Number(value);
  if (!Number.isFinite(number) || number <= 0) {
    console.error(`agent-baseline: --${name} must be a positive number`);
    process.exit(2);
  }
  return number;
}

function positiveInteger(value, name) {
  const number = positiveNumber(value, name);
  if (!Number.isInteger(number)) {
    console.error(`agent-baseline: --${name} must be an integer`);
    process.exit(2);
  }
  return number;
}

function rate(value, name) {
  const number = Number(value);
  if (!Number.isFinite(number) || number < 0 || number > 1) {
    console.error(`agent-baseline: --${name} must be between 0 and 1`);
    process.exit(2);
  }
  return number;
}
