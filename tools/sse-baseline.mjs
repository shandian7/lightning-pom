#!/usr/bin/env node
// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * A dependency-free SSE latency baseline for the operator chat stream.
 *
 * It stands a local OpenAI-compatible stub endpoint, configures the bootstrap tenant's AI_MODEL / AI_BASE_URL /
 * AI_API_KEY variables through the real API, and drives N concurrent `POST /api/v1/ai/chat` streams through the
 * gateway. Each stream records the time to the first event and the time to the `done` event, so the number
 * covers the whole gateway -> aigc -> model stream path rather than a single request's headers.
 *
 * Usage:
 *   node tools/sse-baseline.mjs --login admin --password '...' --requests 40 --concurrency 4
 *
 * The script refuses to overwrite existing AI_* tenant variables unless --overwrite-tenant-variables is passed
 * (use a disposable `STANDALONE_HOME` for repeatable runs). It removes only the variables it wrote.
 */

import http from 'node:http';

const FLAGS = new Set(['help', 'overwrite-tenant-variables']);
const OPTIONS = {
  base: { env: 'LIGHTNINGPOM_SSE_BASE', fallback: 'http://127.0.0.1:18081' },
  login: { env: 'LIGHTNINGPOM_SSE_LOGIN', fallback: '' },
  password: { env: 'LIGHTNINGPOM_SSE_PASSWORD', fallback: '' },
  requests: { env: 'LIGHTNINGPOM_SSE_REQUESTS', fallback: '40' },
  concurrency: { env: 'LIGHTNINGPOM_SSE_CONCURRENCY', fallback: '4' },
  chunks: { env: 'LIGHTNINGPOM_SSE_CHUNKS', fallback: '8' },
  'chunk-bytes': { env: 'LIGHTNINGPOM_SSE_CHUNK_BYTES', fallback: '32' },
  'chunk-delay-ms': { env: 'LIGHTNINGPOM_SSE_CHUNK_DELAY_MS', fallback: '0' },
  'request-timeout-ms': { env: 'LIGHTNINGPOM_SSE_REQUEST_TIMEOUT_MS', fallback: '30000' },
  'max-first-event-p95-ms': { env: 'LIGHTNINGPOM_SSE_MAX_FIRST_EVENT_P95_MS', fallback: '1500' },
  'max-p95-ms': { env: 'LIGHTNINGPOM_SSE_MAX_P95_MS', fallback: '3000' },
  'max-error-rate': { env: 'LIGHTNINGPOM_SSE_MAX_ERROR_RATE', fallback: '0' },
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
  requests: positiveInteger(args.requests, 'requests'),
  concurrency: positiveInteger(args.concurrency, 'concurrency'),
  chunks: positiveInteger(args.chunks, 'chunks'),
  chunkBytes: positiveInteger(args['chunk-bytes'], 'chunk-bytes'),
  chunkDelayMs: nonNegativeNumber(args['chunk-delay-ms'], 'chunk-delay-ms'),
  requestTimeoutMs: positiveNumber(args['request-timeout-ms'], 'request-timeout-ms'),
  maxFirstEventP95Ms: positiveNumber(args['max-first-event-p95-ms'], 'max-first-event-p95-ms'),
  maxP95Ms: positiveNumber(args['max-p95-ms'], 'max-p95-ms'),
  maxErrorRate: rate(args['max-error-rate'], 'max-error-rate'),
  overwriteVariables: args['overwrite-tenant-variables'] === true,
};

if (!config.login || !config.password) {
  console.error('sse-baseline: --login and --password (or LIGHTNINGPOM_SSE_LOGIN/PASSWORD) are required');
  process.exit(2);
}

const stub = await startStub();
let jar = new Map();
let csrf = null;
const writtenVariables = [];
const totals = { firstEvent: [], total: [], events: [], errors: [] };

try {
  await assertHealthy();
  await signIn();
  csrf = await fetchCsrf();
  await configureTenantVariables();
  await runRequests();
} catch (error) {
  console.error(`sse-baseline: ${error instanceof Error ? error.message : error}`);
  process.exitCode = 1;
} finally {
  await cleanupTenantVariables();
  stub.close();
  process.exit(process.exitCode ?? verdict());
}

function verdict() {
  const firstEvents = quantile(totals.firstEvent, 0.95);
  const p95 = quantile(totals.total, 0.95);
  const errors = totals.errors.length;
  const errorRate = errors / Math.max(1, config.requests);
  const p50 = quantile(totals.total, 0.5);
  const p99 = quantile(totals.total, 0.99);
  console.log(
    `sse-baseline: requests=${config.requests} concurrency=${config.concurrency} chunks=${config.chunks} ` +
      `first-event p50=${quantile(totals.firstEvent, 0.5).toFixed(1)}ms p95=${firstEvents.toFixed(1)}ms ` +
      `total p50=${p50.toFixed(1)}ms p95=${p95.toFixed(1)}ms p99=${p99.toFixed(1)}ms errors=${errors} ` +
      `events=${totals.events.reduce((sum, value) => sum + value, 0)}`,
  );
  if (errors > 0) {
    for (const failure of totals.errors.slice(0, 10)) console.error(`sse-baseline: ${failure}`);
  }
  if (errorRate > config.maxErrorRate) {
    console.error(
      `sse-baseline: error rate ${(errorRate * 100).toFixed(2)}% exceeds ${(config.maxErrorRate * 100).toFixed(2)}%`,
    );
    return 1;
  }
  if (firstEvents > config.maxFirstEventP95Ms) {
    console.error(`sse-baseline: first-event p95 ${firstEvents.toFixed(1)}ms exceeds ${config.maxFirstEventP95Ms}ms`);
    return 1;
  }
  if (p95 > config.maxP95Ms) {
    console.error(`sse-baseline: total p95 ${p95.toFixed(1)}ms exceeds ${config.maxP95Ms}ms`);
    return 1;
  }
  return 0;
}

async function runRequests() {
  let next = 0;
  const workers = Array.from({ length: config.concurrency }, () => worker());
  await Promise.all(workers);
  totals.events.sort((left, right) => left - right);

  async function worker() {
    while (true) {
      const index = next++;
      if (index >= config.requests) return;
      await oneChat(index);
    }
  }
}

async function oneChat(index) {
  const started = performance.now();
  let firstEventAt = null;
  let events = 0;
  let terminal = null;
  const response = await fetch(`${config.base}/api/v1/ai/chat`, {
    method: 'POST',
    headers: {
      'content-type': 'application/json',
      accept: 'text/event-stream',
      cookie: cookieHeader(),
      [csrf.headerName]: csrf.token,
    },
    body: JSON.stringify({ messages: [{ role: 'user', content: 'ping' }] }),
    signal: AbortSignal.timeout(config.requestTimeoutMs),
  });
  if (response.status !== 200) {
    totals.errors.push(`chat#${index} -> HTTP ${response.status}`);
    await response.arrayBuffer().catch(() => {});
    totals.firstEvent.push(performance.now() - started);
    totals.total.push(performance.now() - started);
    return;
  }
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (value && firstEventAt === null) {
        firstEventAt = performance.now() - started;
      }
      if (done) break;
      buffer += decoder.decode(value, { stream: true });
      buffer = consumeEvents(buffer);
      if (terminal !== null) break;
    }
    buffer += decoder.decode();
    consumeEvents(buffer);
  } catch (error) {
    totals.errors.push(`chat#${index} stream failed: ${error instanceof Error ? error.message : error}`);
  } finally {
    reader.cancel().catch(() => {});
  }
  const ended = performance.now() - started;
  totals.events.push(events);
  totals.firstEvent.push(firstEventAt === null ? ended : firstEventAt);
  totals.total.push(ended);
  if (terminal !== 'done') {
    totals.errors.push(`chat#${index} ended with ${terminal ?? 'no terminal event'}`);
  }

  function consumeEvents(text) {
    let rest = text;
    while (true) {
      const boundary = rest.indexOf('\n\n');
      if (boundary < 0) return rest;
      const block = rest.slice(0, boundary);
      rest = rest.slice(boundary + 2);
      const event = /^event:(.*)$/m.exec(block)?.[1]?.trim();
      if (!event) continue;
      events++;
      if (event === 'done' || event === 'error') terminal = event;
    }
  }
}

async function configureTenantVariables() {
  const existing = await apiJson('/api/v1/tenant-variables?current=1&size=200');
  const names = new Set((existing.records ?? []).map((record) => record.key));
  const keys = [
    ['AI_BASE_URL', `${stub.baseUrl}/v1`, false],
    ['AI_MODEL', 'stub-model', false],
    ['AI_API_KEY', 'stub-key', true],
  ];
  if (!config.overwriteVariables && keys.some(([key]) => names.has(key))) {
    throw new Error(
      'AI_* tenant variables already exist; use a disposable STANDALONE_HOME or pass --overwrite-tenant-variables',
    );
  }
  for (const [key, value, secret] of keys) {
    await apiJson(`/api/v1/tenant-variables/${key}`, {
      method: 'PUT',
      body: JSON.stringify({ value, secret }),
    });
    writtenVariables.push(key);
  }
}

async function cleanupTenantVariables() {
  if (!csrf) return;
  for (const key of writtenVariables) {
    await apiJson(`/api/v1/tenant-variables/${key}`, { method: 'DELETE' }).catch(() => {});
  }
}

async function signIn() {
  const initial = await fetchCsrf();
  const response = await send('/api/v1/login', {
    method: 'POST',
    headers: { 'content-type': 'application/json', [initial.headerName]: initial.token },
    body: JSON.stringify({ loginName: config.login, password: config.password }),
  });
  if (response.status !== 200) {
    throw new Error(`login answered ${response.status}`);
  }
  await response.arrayBuffer();
}

async function fetchCsrf() {
  const response = await send('/api/v1/csrf', {});
  if (response.status !== 200) {
    throw new Error(`CSRF handshake answered ${response.status}`);
  }
  return response.json();
}

async function apiJson(path, init = {}) {
  const headers = { accept: 'application/json', ...(init.headers ?? {}) };
  if (init.body !== undefined) headers['content-type'] = 'application/json';
  if (init.method && init.method !== 'GET') headers[csrf.headerName] = csrf.token;
  const response = await send(path, { ...init, headers });
  const text = await response.text();
  if (!response.ok) {
    throw new Error(`${init.method ?? 'GET'} ${path} answered ${response.status}: ${text.slice(0, 200)}`);
  }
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

async function startStub() {
  const server = http.createServer((request, response) => {
    if (request.method !== 'POST' || !request.url.endsWith('/chat/completions')) {
      response.writeHead(404);
      response.end();
      return;
    }
    request.resume();
    request.on('end', async () => {
      response.writeHead(200, {
        'content-type': 'text/event-stream',
        'cache-control': 'no-cache',
        connection: 'keep-alive',
      });
      const pad = 'x'.repeat(Math.max(0, config.chunkBytes - 2));
      for (let index = 0; index < config.chunks; index++) {
        response.write(
          `data: ${JSON.stringify({ choices: [{ delta: { content: `c${index}${pad}` } }] })}\n\n`,
        );
        if (config.chunkDelayMs > 0) await sleep(config.chunkDelayMs);
      }
      response.write('data: [DONE]\n\n');
      response.end();
    });
  });
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(0, '127.0.0.1', resolve);
  });
  const address = server.address();
  return {
    baseUrl: `http://127.0.0.1:${address.port}`,
    close: () => server.close(),
  };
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
      console.error(`sse-baseline: unexpected argument ${token}`);
      usage();
      process.exit(2);
    }
    const name = token.slice(2);
    if (FLAGS.has(name)) {
      parsed[name] = true;
      continue;
    }
    if (!(name in OPTIONS)) {
      console.error(`sse-baseline: unknown option --${name}`);
      usage();
      process.exit(2);
    }
    const value = argv[index + 1];
    if (value === undefined || value.startsWith('--')) {
      console.error(`sse-baseline: --${name} needs a value`);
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
  console.log('usage: node tools/sse-baseline.mjs [options]');
  for (const [name, option] of Object.entries(OPTIONS)) {
    console.log(`  --${name}  (default ${option.fallback || '(required)'}; env ${option.env})`);
  }
  console.log('  --overwrite-tenant-variables  (allow overwriting existing AI_* tenant variables)');
}

function positiveNumber(value, name) {
  const number = Number(value);
  if (!Number.isFinite(number) || number <= 0) {
    console.error(`sse-baseline: --${name} must be a positive number`);
    process.exit(2);
  }
  return number;
}

function nonNegativeNumber(value, name) {
  const number = Number(value);
  if (!Number.isFinite(number) || number < 0) {
    console.error(`sse-baseline: --${name} must be zero or positive`);
    process.exit(2);
  }
  return number;
}

function positiveInteger(value, name) {
  const number = positiveNumber(value, name);
  if (!Number.isInteger(number)) {
    console.error(`sse-baseline: --${name} must be an integer`);
    process.exit(2);
  }
  return number;
}

function rate(value, name) {
  const number = Number(value);
  if (!Number.isFinite(number) || number < 0 || number > 1) {
    console.error(`sse-baseline: --${name} must be between 0 and 1`);
    process.exit(2);
  }
  return number;
}
