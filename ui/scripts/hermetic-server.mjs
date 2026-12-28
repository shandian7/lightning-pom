// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * Serves the built console slot with deterministic API answers on an ephemeral loopback port.
 *
 * Visual regression and Lighthouse runs must measure the console itself, not a developer's local
 * database, clock or running backend. Returning a fixed 401 session answer keeps the console on
 * its public sign-in gate, and `/api/v1/oidc/status` answers a fixed disabled-status record.
 */
import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { extname, join, normalize, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

const DEFAULT_STATIC = fileURLToPath(
  new URL('../../next-access-gateway/src/main/resources/static', import.meta.url),
);

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.ico': 'image/x-icon',
  '.woff': 'font/woff',
  '.woff2': 'font/woff2',
  '.txt': 'text/plain; charset=utf-8',
};

/** Fixed API payload for the sign-in gate; exported so unit tests can pin its shape. */
export function stubApiResponse(method, pathname) {
  if (pathname === '/api/v1/session') {
    return { status: 401, body: { code: 'UNAUTHENTICATED', message: 'no active session' } };
  }
  if (pathname === '/api/v1/oidc/status') {
    return { status: 200, body: { enabled: false, displayName: '' } };
  }
  if (pathname === '/api/v1/login/tenants') {
    return { status: 200, body: { tenants: [] } };
  }
  if (pathname.startsWith('/actuator/health')) {
    return { status: 200, body: { status: 'UP' } };
  }
  return { status: 401, body: { code: 'UNAUTHENTICATED', message: 'no active session' } };
}

export function startHermeticServer(options = {}) {
  const staticDir = options.staticDir ?? DEFAULT_STATIC;
  const server = createServer(async (request, response) => {
    try {
      const url = new URL(request.url ?? '/', 'http://127.0.0.1');
      const pathname = decodeURIComponent(url.pathname);
      if (pathname.startsWith('/api/')) {
        const stub = stubApiResponse(request.method ?? 'GET', pathname);
        response.writeHead(stub.status, { 'content-type': MIME['.json'], 'cache-control': 'no-store' });
        response.end(JSON.stringify(stub.body));
        return;
      }
      const relative = pathname.replace(/^\/+/, '');
      const candidate = normalize(join(staticDir, relative));
      const insideSlot = candidate.startsWith(staticDir + sep) || candidate === staticDir;
      const isAssetPath = relative.startsWith('assets/') || extname(relative) !== '';
      const filePath = insideSlot && isAssetPath ? candidate : join(staticDir, 'index.html');
      if (isAssetPath && relative.startsWith('assets/')) {
        try {
          const bytes = await readFile(filePath);
          response.writeHead(200, {
            'content-type': MIME[extname(filePath)] ?? 'application/octet-stream',
            'cache-control': 'public, max-age=3600',
          });
          response.end(bytes);
        } catch {
          response.writeHead(404).end('not found');
        }
        return;
      }
      const target = filePath.endsWith('index.html') ? filePath : candidate;
      try {
        const bytes = await readFile(target);
        response.writeHead(200, {
          'content-type': MIME[extname(target)] ?? 'application/octet-stream',
          'cache-control': 'no-store',
        });
        response.end(bytes);
      } catch {
        const html = await readFile(join(staticDir, 'index.html'));
        response.writeHead(200, { 'content-type': MIME['.html'], 'cache-control': 'no-store' });
        response.end(html);
      }
    } catch (error) {
      response.writeHead(500).end(String(error));
    }
  });
  return new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(0, '127.0.0.1', () => {
      const address = server.address();
      const port = typeof address === 'object' && address !== null ? address.port : 0;
      resolve({
        url: `http://127.0.0.1:${port}`,
        port,
        close: () => new Promise((done) => server.close(() => done())),
      });
    });
  });
}
