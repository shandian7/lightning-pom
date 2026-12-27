// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import react from '@vitejs/plugin-react';
import { createHash } from 'node:crypto';
import { mkdirSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import { dirname, join, relative, sep } from 'node:path';
import { defineConfig, type Plugin } from 'vite';
import { writeBundleReport } from './scripts/bundle-report.js';

const backend = process.env.LIGHTNINGPOM_BACKEND ?? 'http://127.0.0.1:18081';

// The slot is delivered as a committed file, so it is only as fresh as the last `pnpm build`. Maven does not
// run npm, so "fresh" was nobody's claim to check until `next-archtests`'s UiSlotFreshnessTest started reading
// the digest written here. Keep the two lists in step: this side writes, that side recomputes.
const INPUT_FILES = ['index.html', 'vite.config.ts', 'tsconfig.json', 'pnpm-lock.yaml'];
const INPUT_DIRS = ['src', 'public'];
// OS litter inside a walked directory is not a build input, and the digest used to disagree with
// that: an early stamp was computed while Finder had left a .DS_Store inside ui/src, so the committed
// count said 18 while any fresh checkout of the same commit says 17, and the freshness gate went red
// for every clone. The same two names are filtered on the Java side that re-checks this stamp.
const IGNORED_INPUT_NAMES = ['.DS_Store', 'Thumbs.db'];
const STAMP = '../next-access-gateway/src/main/resources/build/ui-src.stamp';

function sourceInputs(root: string): string[] {
  const found: string[] = [];
  const walk = (dir: string): void => {
    for (const entry of readdirSync(dir)) {
      const here = join(dir, entry);
      if (statSync(here).isDirectory()) {
        walk(here);
      } else if (!IGNORED_INPUT_NAMES.includes(entry)) {
        found.push(relative(root, here).split(sep).join('/'));
      }
    }
  };
  for (const dir of INPUT_DIRS) {
    if (statSync(join(root, dir), { throwIfNoEntry: false })?.isDirectory()) {
      walk(join(root, dir));
    }
  }
  for (const file of INPUT_FILES) {
    if (statSync(join(root, file), { throwIfNoEntry: false })?.isFile()) {
      found.push(file);
    }
  }
  return found.sort();
}

function digestOf(root: string): { sha256: string; inputs: number } {
  const outer = createHash('sha256');
  const files = sourceInputs(root);
  for (const file of files) {
    outer.update(file);
    outer.update('\n');
    outer.update(
      createHash('sha256')
        .update(readFileSync(join(root, file)))
        .digest('hex'),
    );
    outer.update('\n');
  }
  return { sha256: outer.digest('hex'), inputs: files.length };
}

function writeSourceStamp(): Plugin {
  return {
    name: 'lightningpom-source-stamp',
    apply: 'build',
    closeBundle() {
      const root = process.cwd();
      const stamp = digestOf(root);
      const target = join(root, STAMP);
      mkdirSync(dirname(target), { recursive: true });
      writeFileSync(target, `sha256=${stamp.sha256}\ninputs=${stamp.inputs}\n`);
      this.info(
        `source stamp ${stamp.sha256.slice(0, 12)} over ${stamp.inputs} inputs -> ${relative(root, target)}`,
      );
    },
  };
}

export default defineConfig({
  plugins: [react(), writeSourceStamp(), writeBundleReport()],
  build: {
    // Decided 2026-11-07: the frontend build is committed into the serving service's own resources so
    // it ships inside the executable jar, and the delivery assertion in next-archtests reads exactly that slot.
    outDir: '../next-access-gateway/src/main/resources/static',
    emptyOutDir: true,
    // Decided 2026-11-13: the first build left one 1,054 KB shared chunk named after whichever module the
    // bundler happened to place first - "FailureAlert" - so the console's largest transfer had a name that said
    // nothing about what it carried and changed whenever the module order did. The groups below split it by where
    // the code comes from, so every chunk has a name and a reason to keep its hash:
    //
    //   react-vendor  the renderer; changes least
    //   antd-icons    the icon set the shell draws with
    //   rc-vendor     the component internals the kit is built from
    //   antd-vendor   the component kit itself
    //   app-core      the console's own shared core: api contract, i18n catalogues, error boundary, hooks
    //   vendor        anything else the first paint needs from node_modules, so a newly added library does not
    //                 recreate the original symptom (an unnamed common chunk) until somebody classifies it
    //
    // Two filters keep this from collapsing back into one vendor chunk:
    //
    // - `tags: ['$initial']` captures only modules reachable from the page's own entry through static imports.
    //   A dependency that only a lazily loaded screen imports (xterm, antd's Upload, the table) stays in that
    //   screen's chunk, so the modulepreload links in index.html still name exactly what the first paint needs.
    // - `minShareCount: 2` captures only modules more than one entry chunk references. A module only the entry
    //   itself imports has no second consumer to share it with and stays in the entry chunk.
    //
    // The split also keeps every chunk under the bundler's 500 KB warning threshold, and the priority order is the
    // cache order: a hash that moves is the one whose sources moved, not every chunk behind it.
    rolldownOptions: {
      output: {
        codeSplitting: {
          groups: [
            {
              name: 'react-vendor',
              priority: 60,
              test: /node_modules[\\/](?:react|react-dom|scheduler)[\\/]/,
              tags: ['$initial'],
              minShareCount: 2,
            },
            {
              // ZRender is ECharts' canvas renderer. Keeping it separate leaves both lazy chunks below the
              // bundler's 500 KB warning threshold instead of hiding a 561 KB combined chart vendor chunk.
              name: 'zrender-vendor',
              priority: 56,
              test: /node_modules[\\/]zrender[\\/]/,
            },
            {
              // ECharts is registered in one place (src/components/echarts.ts) and reached only through the
              // lazily loaded chart screens. Without a group of its own it fell through to whichever screen
              // chunk imported it, so that chunk carried both ECharts and the panels - measured 630,846 bytes
              // on 2026-12-02, 16,446 past the 600 KB per-chunk ceiling, while the JS total stayed under its
              // own and the sum-only inventory test saw nothing. The two filters below are deliberately
              // absent: `tags: ['$initial']` and `minShareCount: 2` are what keep a lazy dependency inside
              // its screen, and pulling ECharts out is exactly what this group is for.
              name: 'echarts-vendor',
              priority: 55,
              test: /node_modules[\\/]echarts[\\/]/,
            },
            {
              name: 'antd-icons',
              priority: 50,
              test: /node_modules[\\/]@ant-design[\\/](?:icons|colors|fast-color)[\\/]/,
              tags: ['$initial'],
              minShareCount: 2,
            },
            {
              name: 'rc-vendor',
              priority: 40,
              test: /node_modules[\\/](?:@rc-component|rc-[^\\/]+)[\\/]/,
              tags: ['$initial'],
              minShareCount: 2,
            },
            {
              name: 'antd-vendor',
              priority: 30,
              test: /node_modules[\\/](?:antd|@ant-design)[\\/]/,
              tags: ['$initial'],
              minShareCount: 2,
            },
            {
              name: 'app-core',
              priority: 20,
              test: /[\\/]ui[\\/]src[\\/]/,
              tags: ['$initial'],
              minShareCount: 2,
            },
            {
              name: 'vendor',
              priority: 10,
              test: /node_modules[\\/]/,
              tags: ['$initial'],
              minShareCount: 2,
            },
          ],
        },
      },
    },
  },
  server: {
    proxy: {
      // Same origin for the browser: the session cookie and the CSRF token are documented for a
      // same-origin deployment, and the backend has no CORS configuration to reason about.
      '/api': { target: backend, changeOrigin: false, ws: true },
      // The reconnect probe reads the one anonymous management route; without this line a dev build would ask
      // the vite server for it and get the shell's index.html back, which parses as "not UP" and pins the
      // console in the reconnect banner for ever.
      '/actuator': { target: backend, changeOrigin: false },
    },
  },
});
