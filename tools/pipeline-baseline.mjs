#!/usr/bin/env node
// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * A dependency-free pipeline-trigger baseline against a running control plane.
 *
 * It creates one APPROVAL-only pipeline (which pauses without needing an agent or runner), then drives N
 * concurrent MANUAL run starts through the gateway and records the trigger-accept latency. Each accepted run
 * is cancelled immediately so the database returns to rest. The pipeline is deleted at the end.
 *
 * Usage:
 *   node tools/pipeline-baseline.mjs --login admin --password '...' --requests 20 --concurrency 4
 */

const FLAGS = new Set(['help']);
const OPTIONS = {
  base: { env: 'LIGHTNINGPOM_PIPELINE_BASE', fallback: 'http://127.0.0.1:18081' },
  login: { env: 'LIGHTNINGPOM_PIPELINE_LOGIN', fallback: '' },
  password: { env: 'LIGHTNINGPOM_PIPELINE_PASSWORD', fallback: '' },
  requests: { env: 'LIGHTNINGPOM_PIPELINE_REQUESTS', fallback: '20' },
  concurrency: { env: 'LIGHTNINGPOM_PIPELINE_CONCURRENCY', fallback: '4' },
  'request-timeout-ms': { env: 'LIGHTNINGPOM_PIPELINE_REQUEST_TIMEOUT_MS', fallback: '20000' },
  'max-p95-ms': { env: 'LIGHTNINGPOM_PIPELINE_MAX_P95_MS', fallback: '2000' },
  'max-error-rate': { env: 'LIGHTNINGPOM_PIPELINE_MAX_ERROR_RATE', fallback: '0' },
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
  requestTimeoutMs: positiveNumber(args['request-timeout-ms'], 'request-timeout-ms'),
  maxP95Ms: positiveNumber(args['max-p95-ms'], 'max-p95-ms'),
  maxErrorRate: rate(args['max-error-rate'], 'max-error-rate'),
};
if (!config.login || !config.password) {
  console.error('pipeline-baseline: --login and --password (or LIGHTNINGPOM_PIPELINE_LOGIN/PASSWORD) are required');
  process.exit(2);
}

let jar = new Map();
let csrf = null;
const pipelineIds = [];
const latency = [];
const errors = [];

try {
  await assertHealthy();
  await signIn();
  csrf = await fetchCsrf();
  for (let index = 0; index < config.requests; index += 1) {
    pipelineIds.push(await createPipeline(index));
  }
  await runTriggers();
} catch (error) {
  errors.push(error instanceof Error ? error.message : String(error));
} finally {
  await cleanupPipeline();
  const code = verdict();
  process.exit(code);
}

function verdict() {
  const p50 = quantile(latency, 0.5);
  const p95 = quantile(latency, 0.95);
  const p99 = quantile(latency, 0.99);
  const errorRate = errors.length / Math.max(1, config.requests);
  console.log(
    `pipeline-baseline: requests=${config.requests} concurrency=${config.concurrency} ` +
      `trigger p50=${p50.toFixed(1)}ms p95=${p95.toFixed(1)}ms p99=${p99.toFixed(1)}ms errors=${errors.length}`,
  );
  for (const failure of errors.slice(0, 10)) console.error(`pipeline-baseline: ${failure}`);
  if (errorRate > config.maxErrorRate) {
    console.error(`pipeline-baseline: error rate ${(errorRate * 100).toFixed(2)}% exceeds limit`);
    return 1;
  }
  if (p95 > config.maxP95Ms) {
    console.error(`pipeline-baseline: p95 ${p95.toFixed(1)}ms exceeds ${config.maxP95Ms}ms`);
    return 1;
  }
  return 0;
}

async function createPipeline(index) {
  const session = await apiJson('/api/v1/session');
  const body = {
    name: `baseline-${Date.now()}-${index}`,
    enabled: true,
    stages: [
      {
        stageKey: 'approval',
        kind: 'APPROVAL',
        positionIndex: 0,
        configVersion: 1,
        config: {
          approverIds: [session.id],
          approvalTimeoutSeconds: 600,
          approvalTimeoutAction: 'FAIL',
        },
        failurePolicy: 'STOP',
        runIf: 'ON_SUCCESS',
        timeoutSeconds: 600,
        enabled: true,
      },
    ],
  };
  const response = await apiJson('/api/v1/pipelines', { method: 'POST', body: JSON.stringify(body) });
  if (!response.id) throw new Error('pipeline create returned no id');
  return response.id;
}

async function runTriggers() {
  let next = 0;
  const workers = Array.from({ length: config.concurrency }, () => worker());
  await Promise.all(workers);

  async function worker() {
    while (true) {
      const index = next++;
      if (index >= config.requests) return;
      const started = performance.now();
      try {
        const response = await apiJson(`/api/v1/pipelines/${pipelineIds[index]}/runs`, {
          method: 'POST',
          body: JSON.stringify({
            triggerSource: 'MANUAL',
            idempotencyKey: `baseline-${Date.now()}-${index}-${Math.random().toString(16).slice(2)}`,
            parameters: {},
            priority: 5,
          }),
          expectStatus: [200, 202],
        });
        latency.push(performance.now() - started);
        if (response.id) {
          await apiJson(`/api/v1/pipeline-runs/${response.id}/cancel`, {
            method: 'POST',
            expectStatus: [200, 202, 204, 409],
          }).catch(() => {});
        }
      } catch (error) {
        latency.push(performance.now() - started);
        errors.push(`trigger#${index}: ${error instanceof Error ? error.message : error}`);
      }
    }
  }
}

async function cleanupPipeline() {
  if (!csrf) return;
  for (const id of pipelineIds) {
    await apiJson(`/api/v1/pipelines/${id}`, { method: 'DELETE' }).catch(() => {});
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
  const expected = init.expectStatus ?? [200, 201, 202, 204];
  if (!expected.includes(response.status)) {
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

function quantile(values, fraction) {
  if (values.length === 0) return 0;
  const sorted = [...values].sort((left, right) => left - right);
  const index = Math.min(sorted.length - 1, Math.max(0, Math.ceil(fraction * sorted.length) - 1));
  return sorted[index];
}

function parseArgs(argv) {
  const parsed = {};
  for (let index = 0; index < argv.length; index += 1) {
    const token = argv[index];
    if (!token.startsWith('--')) {
      console.error(`pipeline-baseline: unexpected argument ${token}`);
      usage();
      process.exit(2);
    }
    const name = token.slice(2);
    if (FLAGS.has(name)) {
      parsed[name] = true;
      continue;
    }
    if (!(name in OPTIONS)) {
      console.error(`pipeline-baseline: unknown option --${name}`);
      usage();
      process.exit(2);
    }
    const value = argv[index + 1];
    if (value === undefined || value.startsWith('--')) {
      console.error(`pipeline-baseline: --${name} needs a value`);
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
  console.log('usage: node tools/pipeline-baseline.mjs [options]');
  for (const [name, option] of Object.entries(OPTIONS)) {
    console.log(`  --${name}  (default ${option.fallback || '(required)'}; env ${option.env})`);
  }
}

function positiveNumber(value, name) {
  const number = Number(value);
  if (!Number.isFinite(number) || number <= 0) {
    console.error(`pipeline-baseline: --${name} must be a positive number`);
    process.exit(2);
  }
  return number;
}

function positiveInteger(value, name) {
  const number = positiveNumber(value, name);
  if (!Number.isInteger(number)) {
    console.error(`pipeline-baseline: --${name} must be an integer`);
    process.exit(2);
  }
  return number;
}

function rate(value, name) {
  const number = Number(value);
  if (!Number.isFinite(number) || number < 0 || number > 1) {
    console.error(`pipeline-baseline: --${name} must be between 0 and 1`);
    process.exit(2);
  }
  return number;
}
