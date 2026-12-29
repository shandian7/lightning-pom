#!/usr/bin/env node
// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * A small, dependency-free load and soak driver for a running service.
 *
 * It is deliberately outside the Maven reactor: the default gates must not need a booted process,
 * and a soak that runs for minutes belongs on a schedule. Each worker signs in through the real
 * cookie + CSRF handshake, then keeps reading the routes an idle console reads. That exercises the
 * session store, the authorization filter and the read side without mutating tenant data.
 *
 * The routes below are the ones the identity service serves, because that is the service that owns
 * the handshake the whole console depends on. The other two read routes an idle console used to
 * touch now live in other services (the operations summary in the access gateway, the alert
 * summary in observability), and a standalone process keeps its own session store: the cookie
 * minted here is not the cookie those services would read. Soaking the console as a whole needs
 * one process to front them, which is a decision about the split, not a change to this script.
 *
 * Usage:
 *   node tools/soak-test.mjs --login admin --password '...' --duration 300 --concurrency 4
 *   node tools/soak-test.mjs --routes '/api/v1/pipelines?current=1&size=20,/api/v1/audit/tail?limit=20' ...
 *
 * Every option has an environment fallback so the workflow can keep the credentials out of the
 * command line. The exit code is the gate: request errors above --max-error-rate, a p95 above
 * --max-p95-ms, or a p99 above --max-p99-ms fails the run.
 *
 * One caveat about --concurrency: each worker signs in for itself, and the login throttle counts an
 * in-flight attempt against its source before the password is checked (LoginThrottle.MAX_FAILURES =
 * 10 per 15 minutes, refunded on success). Sign-ins above ten workers that start together are
 * therefore refused with 401 - the throttle, not the read path - and the run reports them as
 * `login -> 401` in the failure sample. Keep --concurrency at 10 or below when the numbers are meant
 * to describe reads, or point several workers at one session.
 */

const FLAGS = new Set(['help']);
const OPTIONS = {
  base: { env: 'LIGHTNINGPOM_SOAK_BASE', fallback: 'http://127.0.0.1:18081' },
  login: { env: 'LIGHTNINGPOM_SOAK_LOGIN', fallback: '' },
  password: { env: 'LIGHTNINGPOM_SOAK_PASSWORD', fallback: '' },
  duration: { env: 'LIGHTNINGPOM_SOAK_DURATION', fallback: '120' },
  concurrency: { env: 'LIGHTNINGPOM_SOAK_CONCURRENCY', fallback: '4' },
  'think-ms': { env: 'LIGHTNINGPOM_SOAK_THINK_MS', fallback: '50' },
  'request-timeout-ms': { env: 'LIGHTNINGPOM_SOAK_REQUEST_TIMEOUT_MS', fallback: '10000' },
  'max-p95-ms': { env: 'LIGHTNINGPOM_SOAK_MAX_P95_MS', fallback: '1500' },
  'max-p99-ms': { env: 'LIGHTNINGPOM_SOAK_MAX_P99_MS', fallback: '3000' },
  'max-error-rate': { env: 'LIGHTNINGPOM_SOAK_MAX_ERROR_RATE', fallback: '0.01' },
  routes: { env: 'LIGHTNINGPOM_SOAK_ROUTES', fallback: '' },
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
  durationSeconds: positiveNumber(args.duration, 'duration'),
  concurrency: positiveInteger(args.concurrency, 'concurrency'),
  thinkMs: nonNegativeNumber(args['think-ms'], 'think-ms'),
  requestTimeoutMs: positiveNumber(args['request-timeout-ms'], 'request-timeout-ms'),
  maxP95Ms: positiveNumber(args['max-p95-ms'], 'max-p95-ms'),
  maxP99Ms: positiveNumber(args['max-p99-ms'], 'max-p99-ms'),
  maxErrorRate: rate(args['max-error-rate'], 'max-error-rate'),
  routes: String(args.routes)
    .split(',')
    .map((route) => route.trim())
    .filter((route) => route.length > 0),
};

if (!config.login || !config.password) {
  console.error('soak: --login and --password (or LIGHTNINGPOM_SOAK_LOGIN/PASSWORD) are required');
  process.exit(2);
}

const READ_ROUTES =
  config.routes.length > 0
    ? config.routes
    : ['/api/v1/session', '/api/v1/sessions?current=1&size=20'];

const latency = [];
const statuses = new Map();
const failures = [];
let requests = 0;
let unexpected = 0;
let signInFailures = 0;

const started = performance.now();
const deadline = started + config.durationSeconds * 1000;

console.log(
  `soak: ${config.base} for ${config.durationSeconds}s, ${config.concurrency} worker(s), ` +
    `${config.thinkMs}ms think time, routes ${READ_ROUTES.join(', ')}`,
);

await assertHealthy();

const workers = Array.from({ length: config.concurrency }, (_, index) => worker(index + 1));
await Promise.all(workers);

latency.sort((a, b) => a - b);
const elapsedSeconds = (performance.now() - started) / 1000;
const p50 = percentile(0.5);
const p95 = percentile(0.95);
const p99 = percentile(0.99);
const errorRate = requests === 0 ? 1 : unexpected / requests;

console.log('');
console.log(`soak: ${requests} request(s) in ${elapsedSeconds.toFixed(1)}s (${(requests / elapsedSeconds).toFixed(1)} req/s)`);
console.log(
  `soak: latency p50 ${p50.toFixed(1)}ms p95 ${p95.toFixed(1)}ms p99 ${p99.toFixed(1)}ms ` +
    `max ${(latency.at(-1) ?? 0).toFixed(1)}ms`,
);
console.log(`soak: status ${formatStatuses()}`);
console.log(`soak: unexpected ${unexpected}/${requests} (${(errorRate * 100).toFixed(2)}%)`);

if (failures.length > 0) {
  const sample = failures.slice(0, 5).join('; ');
  console.error(`soak: first failures: ${sample}`);
}

let failed = false;
if (signInFailures > 0) {
  console.error(`soak: ${signInFailures} worker(s) could not sign in`);
  failed = true;
}
if (requests === 0) {
  console.error('soak: no request completed');
  failed = true;
}
if (errorRate > config.maxErrorRate) {
  console.error(`soak: error rate ${(errorRate * 100).toFixed(2)}% exceeds ${(config.maxErrorRate * 100).toFixed(2)}%`);
  failed = true;
}
if (p95 > config.maxP95Ms) {
  console.error(`soak: p95 ${p95.toFixed(1)}ms exceeds ${config.maxP95Ms}ms`);
  failed = true;
}
if (p99 > config.maxP99Ms) {
  console.error(`soak: p99 ${p99.toFixed(1)}ms exceeds ${config.maxP99Ms}ms`);
  failed = true;
}
process.exit(failed ? 1 : 0);

async function worker(id) {
  const session = await signIn(id);
  if (session === null) return;

  let turn = id % READ_ROUTES.length;
  while (performance.now() < deadline) {
    const route = READ_ROUTES[turn % READ_ROUTES.length];
    turn += 1;
    const result = await session.get(route);
    requests += 1;
    latency.push(result.ms);
    statuses.set(result.status, (statuses.get(result.status) ?? 0) + 1);
    if (result.status < 200 || result.status >= 300) {
      unexpected += 1;
      if (failures.length < 20) failures.push(`${route} -> ${result.status}`);
    }
    if (config.thinkMs > 0) await sleep(config.thinkMs);
  }
}

async function signIn(id) {
  const jar = new Map();
  const csrfResponse = await send(jar, '/api/v1/csrf', {});
  if (csrfResponse.status !== 200) {
    unexpected += 1;
    signInFailures += 1;
    failures.push(`worker ${id}: CSRF handshake -> ${csrfResponse.status}`);
    return null;
  }
  const csrf = await csrfResponse.response.json();
  const loginResponse = await send(jar, '/api/v1/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', [csrf.headerName]: csrf.token },
    body: JSON.stringify({ loginName: config.login, password: config.password }),
  });
  if (loginResponse.status !== 200) {
    unexpected += 1;
    signInFailures += 1;
    failures.push(`worker ${id}: login -> ${loginResponse.status}`);
    return null;
  }
  await loginResponse.response.arrayBuffer();
  return {
    get: (route) => send(jar, route, {}),
  };
}

async function assertHealthy() {
  try {
    const response = await fetch(`${config.base}/actuator/health`, {
      signal: AbortSignal.timeout(config.requestTimeoutMs),
    });
    if (response.status !== 200) {
      console.error(`soak: health probe answered ${response.status}`);
      process.exit(1);
    }
    const body = await response.json();
    if (body.status !== 'UP') {
      console.error(`soak: health probe reported ${body.status}`);
      process.exit(1);
    }
  } catch (error) {
    console.error(`soak: health probe failed: ${error instanceof Error ? error.message : error}`);
    process.exit(1);
  }
}

async function send(jar, path, init) {
  const headers = new Headers(init.headers);
  if (jar.size > 0) {
    headers.set('cookie', [...jar.entries()].map(([name, value]) => `${name}=${value}`).join('; '));
  }
  const startedAt = performance.now();
  try {
    const response = await fetch(`${config.base}${path}`, {
      ...init,
      headers,
      redirect: 'manual',
      signal: AbortSignal.timeout(config.requestTimeoutMs),
    });
    storeCookies(jar, response);
    return { status: response.status, ms: performance.now() - startedAt, response };
  } catch (error) {
    if (failures.length < 20) {
      failures.push(`${path} -> ${error instanceof Error ? error.message : error}`);
    }
    return { status: 0, ms: performance.now() - startedAt };
  }
}

function storeCookies(jar, response) {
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
    if (value === '' || /max-age=0/i.test(header)) {
      jar.delete(name);
    } else {
      jar.set(name, value);
    }
  }
}

function parseArgs(argv) {
  const parsed = {};
  for (let index = 0; index < argv.length; index += 1) {
    const token = argv[index];
    if (!token.startsWith('--')) {
      console.error(`soak: unexpected argument ${token}`);
      usage();
      process.exit(2);
    }
    const name = token.slice(2);
    if (FLAGS.has(name)) {
      parsed[name] = true;
      continue;
    }
    if (!(name in OPTIONS)) {
      console.error(`soak: unknown option --${name}`);
      usage();
      process.exit(2);
    }
    const value = argv[index + 1];
    if (value === undefined || value.startsWith('--')) {
      console.error(`soak: --${name} needs a value`);
      process.exit(2);
    }
    parsed[name] = value;
    index += 1;
  }
  for (const [name, option] of Object.entries(OPTIONS)) {
    if (parsed[name] === undefined) {
      parsed[name] = process.env[option.env] ?? option.fallback;
    }
  }
  return parsed;
}

function usage() {
  console.log('usage: node tools/soak-test.mjs [options]');
  for (const [name, option] of Object.entries(OPTIONS)) {
    console.log(`  --${name}  (default ${option.fallback || '(required)'}; env ${option.env})`);
  }
}

function positiveNumber(value, name) {
  const number = Number(value);
  if (!Number.isFinite(number) || number <= 0) {
    console.error(`soak: --${name} must be a positive number`);
    process.exit(2);
  }
  return number;
}

function nonNegativeNumber(value, name) {
  const number = Number(value);
  if (!Number.isFinite(number) || number < 0) {
    console.error(`soak: --${name} must be zero or a positive number`);
    process.exit(2);
  }
  return number;
}

function positiveInteger(value, name) {
  const number = positiveNumber(value, name);
  if (!Number.isInteger(number)) {
    console.error(`soak: --${name} must be an integer`);
    process.exit(2);
  }
  return number;
}

function rate(value, name) {
  const number = Number(value);
  if (!Number.isFinite(number) || number < 0 || number > 1) {
    console.error(`soak: --${name} must be between 0 and 1`);
    process.exit(2);
  }
  return number;
}

function percentile(fraction) {
  if (latency.length === 0) return 0;
  return latency[Math.min(latency.length - 1, Math.floor(latency.length * fraction))];
}

function formatStatuses() {
  return [...statuses.entries()]
    .sort(([left], [right]) => left - right)
    .map(([status, count]) => `${status}:${count}`)
    .join(' ');
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}
