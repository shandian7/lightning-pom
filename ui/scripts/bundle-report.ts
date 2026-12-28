// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * Zero-dependency bundle visualizer and route first-paint inventory.
 *
 * The delivery gate already watches the sum of all 61 chunks and the largest single chunk, but
 * neither number answers "what does opening screen X actually download?": a route can pull a
 * megabyte of chart or terminal vendor chunks through its lazy chunk's static imports while the
 * totals stay flat. This plugin reads the emitted bundle graph once at build time and writes two
 * ignored files under ui/reports:
 *
 *   bundle-report.json      machine-readable entry and per-route JS first-paint closures
 *   bundle-visualizer.html  a self-contained chart of every chunk and the routes that need it
 *
 * The report is uploaded as a CI artifact rather than committed: it is a build observation, not a
 * source of truth. The committed part is the budget baseline that `check-route-budgets.mjs`
 * compares against these measurements.
 */
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { basename, join, relative, resolve } from 'node:path';
import type { Plugin } from 'vite';

type EmittedChunk = {
  fileName: string;
  code: string;
  type: string;
  isEntry?: boolean;
  imports: string[];
  dynamicImports?: string[];
  facadeModuleId?: string | null;
  viteMetadata?: { importedCss?: Iterable<string> };
};

type ChunkRow = {
  fileName: string;
  bytes: number;
  isEntry: boolean;
  entryShared: boolean;
  routes: string[];
  imports: string[];
};

type RouteRow = {
  chunk: string;
  ownBytes: number;
  firstPaintJs: number;
  chunks: string[];
  cssChunks: string[];
  dynamicChunks: string[];
};

export type BundleReport = {
  schema: 1;
  entry: { chunks: string[]; bytes: number; cssChunks: string[]; cssBytes: number };
  routes: Record<string, RouteRow>;
  chunks: ChunkRow[];
  totals: { jsBytes: number; jsChunks: number; largestChunk: string; largestChunkBytes: number };
};

const ROUTE_SOURCE = 'src/screens/ScreenOutlet.tsx';
const SCREENS_DIR = 'src/screens';
const REPORT_DIR = 'reports';

function posix(path: string): string {
  return path.replaceAll('\\', '/');
}

function routeSources(root: string): { key: string; sourceBase: string; chunkBase: string }[] {
  const text = readFileSync(join(root, ROUTE_SOURCE), 'utf8');
  const pattern = /\blazy\(\s*\(\)\s*=>\s*import\(\s*['"](\.\/[^'"]+)['"]\s*\)/gs;
  const found: { key: string; sourceBase: string; chunkBase: string }[] = [];
  for (const match of text.matchAll(pattern)) {
    const spec = match[1];
    if (!spec) {
      continue;
    }
    const abs = resolve(join(root, SCREENS_DIR), spec);
    const key = posix(relative(join(root, SCREENS_DIR), abs));
    found.push({
      key,
      sourceBase: posix(abs),
      chunkBase: basename(abs).replace(/\.[^.]+$/, ''),
    });
  }
  if (found.length === 0) {
    throw new Error(`no lazy routes found in ${ROUTE_SOURCE}; the route budget report would be empty`);
  }
  return found;
}

/** Static-import closure, including the starting chunk, over the emitted graph. */
function staticClosure(start: string[], chunks: Map<string, EmittedChunk>): Set<string> {
  const seen = new Set<string>();
  const queue = [...start];
  while (queue.length > 0) {
    const name = queue.pop();
    if (!name || seen.has(name)) {
      continue;
    }
    seen.add(name);
    for (const dep of chunks.get(name)?.imports ?? []) {
      if (!seen.has(dep)) {
        queue.push(dep);
      }
    }
  }
  return seen;
}

function cssOf(names: Iterable<string>, chunks: Map<string, EmittedChunk>): Set<string> {
  const css = new Set<string>();
  for (const name of names) {
    for (const file of chunks.get(name)?.viteMetadata?.importedCss ?? []) {
      css.add(file);
    }
  }
  return css;
}

function sizeOf(outDir: string, name: string): number {
  return Buffer.byteLength(readFileSync(join(outDir, name)));
}

function analyze(outDir: string, bundle: Record<string, EmittedChunk>, root: string): BundleReport {
  const chunks = new Map<string, EmittedChunk>();
  for (const [name, chunk] of Object.entries(bundle)) {
    if (chunk.type === 'chunk') {
      chunks.set(name, chunk);
    }
  }
  const htmlAsset = bundle['index.html'];
  const html =
    htmlAsset && 'source' in htmlAsset
      ? String(htmlAsset.source)
      : readFileSync(join(outDir, 'index.html'), 'utf8');
  const htmlJs = [
    ...new Set(
      [...html.matchAll(/assets\/([\w.-]+\.js)/g)].flatMap((m) => (m[1] ? [`assets/${m[1]}`] : [])),
    ),
  ];
  const missing = htmlJs.filter((name) => !chunks.has(name));
  if (missing.length > 0) {
    throw new Error(`index.html references chunks missing from the bundle: ${missing.join(', ')}`);
  }
  const entrySet = staticClosure(htmlJs, chunks);
  const entryCss = cssOf(entrySet, chunks);
  const entryBytes = [...entrySet].reduce((sum, name) => sum + sizeOf(outDir, name), 0);

  const routes: Record<string, RouteRow> = {};
  const routeByChunk = new Map<string, string[]>();
  for (const route of routeSources(root)) {
    let match: EmittedChunk | undefined;
    for (const chunk of chunks.values()) {
      const facade = chunk.facadeModuleId ? (posix(chunk.facadeModuleId).split('?')[0] ?? '') : '';
      if (facade.startsWith(`${route.sourceBase}.`)) {
        match = chunk;
        break;
      }
    }
    if (!match) {
      for (const chunk of chunks.values()) {
        if (chunk.fileName.startsWith(`${route.chunkBase}-`) && chunk.fileName.endsWith('.js')) {
          match = chunk;
          break;
        }
      }
    }
    if (!match) {
      throw new Error(`no emitted chunk found for lazy route ${route.key} in ${ROUTE_SOURCE}`);
    }
    const closure = staticClosure([match.fileName], chunks);
    const firstPaint = new Set([...entrySet, ...closure]);
    const ownCss = cssOf(closure, chunks);
    const ownBytes = [...closure].reduce((sum, name) => sum + sizeOf(outDir, name), 0);
    routes[route.key] = {
      chunk: match.fileName,
      ownBytes,
      firstPaintJs: [...firstPaint].reduce((sum, name) => sum + sizeOf(outDir, name), 0),
      chunks: [...closure].sort(),
      cssChunks: [...ownCss].sort(),
      dynamicChunks: (match.dynamicImports ?? []).slice().sort(),
    };
    for (const name of closure) {
      const list = routeByChunk.get(name) ?? [];
      list.push(route.key);
      routeByChunk.set(name, list);
    }
  }

  const rows: ChunkRow[] = [...chunks.values()]
    .map((chunk) => ({
      fileName: chunk.fileName,
      bytes: sizeOf(outDir, chunk.fileName),
      isEntry: Boolean(chunk.isEntry),
      entryShared: entrySet.has(chunk.fileName),
      routes: (routeByChunk.get(chunk.fileName) ?? []).sort(),
      imports: chunk.imports.slice().sort(),
    }))
    .sort((a, b) => b.bytes - a.bytes || a.fileName.localeCompare(b.fileName));

  const largest = rows[0];
  return {
    schema: 1,
    entry: {
      chunks: [...entrySet].sort(),
      bytes: entryBytes,
      cssChunks: [...entryCss].sort(),
      cssBytes: [...entryCss].reduce((sum, name) => sum + sizeOf(outDir, name), 0),
    },
    routes,
    chunks: rows,
    totals: {
      jsBytes: rows.reduce((sum, row) => sum + row.bytes, 0),
      jsChunks: rows.length,
      largestChunk: largest?.fileName ?? '',
      largestChunkBytes: largest?.bytes ?? 0,
    },
  };
}

function escapeHtml(value: string): string {
  return value
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;')
    .replaceAll('"', '&quot;');
}

function renderHtml(report: BundleReport, budgets: Record<string, number> | null): string {
  const max = Math.max(1, ...report.chunks.map((c) => c.bytes));
  const chunkRows = report.chunks
    .map((c, index) => {
      const width = ((c.bytes / max) * 100).toFixed(2);
      const tags = [
        c.isEntry ? 'entry' : '',
        c.entryShared ? 'shell' : '',
        ...c.routes.slice(0, 3),
        ...(c.routes.length > 3 ? [`+${c.routes.length - 3}`] : []),
      ]
        .filter(Boolean)
        .map((tag) => `<span class="tag">${escapeHtml(tag)}</span>`)
        .join('');
      return `<tr><td>${index + 1}</td><td class="name">${escapeHtml(c.fileName)}</td><td class="num">${c.bytes.toLocaleString('en-US')}</td><td class="bar"><div style="width:${width}%"></div></td><td>${tags}</td></tr>`;
    })
    .join('\n');

  const routeRows = Object.entries(report.routes)
    .sort((a, b) => b[1].firstPaintJs - a[1].firstPaintJs)
    .map(([key, row]) => {
      const budget = budgets?.[key];
      const status =
        budget === undefined
          ? ''
          : row.firstPaintJs <= budget
            ? '<span class="ok">within</span>'
            : '<span class="bad">over</span>';
      return `<tr><td class="name">${escapeHtml(key)}</td><td>${escapeHtml(row.chunk)}</td><td class="num">${row.ownBytes.toLocaleString('en-US')}</td><td class="num">${row.firstPaintJs.toLocaleString('en-US')}</td><td class="num">${budget?.toLocaleString('en-US') ?? '—'}</td><td>${status}</td></tr>`;
    })
    .join('\n');

  return `<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>LightningPom UI bundle visualizer</title>
<style>
:root{color-scheme:light dark;font:14px/1.5 system-ui,sans-serif}
body{margin:0;padding:24px;max-width:1180px;margin-inline:auto}
h1,h2{font-weight:600}h1{font-size:20px;margin:0 0 8px}h2{font-size:16px;margin:28px 0 10px}
p{color:#64748b;margin:0 0 12px}
table{width:100%;border-collapse:collapse;font-variant-numeric:tabular-nums}
th,td{text-align:left;padding:6px 10px;border-bottom:1px solid #e2e8f0}
th{font-size:12px;color:#64748b;text-transform:uppercase;letter-spacing:.04em}
td.num,th.num{text-align:right}.name{font-family:ui-monospace,monospace;font-size:12px}
.bar div{height:10px;background:#0d9488;border-radius:3px;min-width:2px}
.tag{display:inline-block;margin:0 4px 2px 0;padding:1px 6px;border-radius:4px;background:#f1f5f9;color:#334155;font-size:11px}
.ok{color:#0f766e;font-weight:600}.bad{color:#b91c1c;font-weight:600}
.cards{display:flex;gap:12px;flex-wrap:wrap;margin:16px 0}
.card{border:1px solid #e2e8f0;border-radius:8px;padding:10px 14px;min-width:150px}
.card strong{display:block;font-size:18px}.card span{font-size:12px;color:#64748b}
</style></head><body>
<h1>LightningPom UI bundle visualizer</h1>
<p>Produced by <code>ui/scripts/bundle-report.ts</code> during <code>pnpm build</code>; the checked-in gate is <code>pnpm check:route-budgets</code>. JS only, gzip not applied.</p>
<div class="cards">
<div class="card"><strong>${report.totals.jsBytes.toLocaleString('en-US')}</strong><span>total JS / ${report.totals.jsChunks} chunks</span></div>
<div class="card"><strong>${report.entry.bytes.toLocaleString('en-US')}</strong><span>entry first-paint JS</span></div>
<div class="card"><strong>${report.entry.cssBytes.toLocaleString('en-US')}</strong><span>entry CSS</span></div>
<div class="card"><strong>${report.totals.largestChunkBytes.toLocaleString('en-US')}</strong><span>largest chunk</span></div>
</div>
<h2>Route first-paint JS (entry + lazy chunk + static imports)</h2>
<table><thead><tr><th>Route</th><th>Lazy chunk</th><th class="num">Own JS</th><th class="num">First paint</th><th class="num">Budget</th><th>Gate</th></tr></thead><tbody>
${routeRows}
</tbody></table>
<h2>Every emitted chunk</h2>
<table><thead><tr><th>#</th><th>Chunk</th><th class="num">Bytes</th><th>Share of largest</th><th>Owners</th></tr></thead><tbody>
${chunkRows}
</tbody></table>
</body></html>
`;
}

export function writeBundleReport(): Plugin {
  return {
    name: 'lightningpom-bundle-report',
    apply: 'build',
    writeBundle(options, bundle) {
      const root = process.cwd();
      const outDir = resolve(root, options.dir ?? '../next-access-gateway/src/main/resources/static');
      const report = analyze(outDir, bundle as unknown as Record<string, EmittedChunk>, root);
      const budgetPath = join(root, 'scripts', 'route-budget-baseline.json');
      let budgets: Record<string, number> | null = null;
      try {
        const parsed = JSON.parse(readFileSync(budgetPath, 'utf8')) as {
          routes?: Record<string, { budgetBytes?: number }>;
        };
        if (parsed.routes) {
          budgets = Object.fromEntries(
            Object.entries(parsed.routes).map(([key, value]) => [key, value.budgetBytes ?? 0]),
          );
        }
      } catch {
        // First build before the baseline exists: the report still renders, without a gate column.
      }
      const target = join(root, REPORT_DIR);
      mkdirSync(target, { recursive: true });
      writeFileSync(join(target, 'bundle-report.json'), `${JSON.stringify(report, null, 2)}\n`);
      writeFileSync(join(target, 'bundle-visualizer.html'), renderHtml(report, budgets));
      this.info(
        `bundle report ${report.routes ? Object.keys(report.routes).length : 0} routes, ` +
          `entry ${report.entry.bytes} bytes -> ${relative(root, target)}`,
      );
    },
  };
}
