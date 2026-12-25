// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { fileURLToPath } from 'node:url';
import { defineConfig } from 'vitest/config';

// Separate from vite.config.ts on purpose: the build config computes the source stamp and aims its
// output at the control plane's resources, none of which a unit test has any business touching. The
// stamp plugin declares apply: 'build', so even a shared config would not run it here - keeping this
// file apart makes that an fact of structure rather than of invocation.
export default defineConfig({
  // The unit tests never load the real library: jsdom has no canvas, no laid-out boxes and a measure-text
  // stub for `getContext`, so a real `echarts.init` cannot draw. The stub keeps every export the console
  // imports; what a chart says - its accessible label and the same numbers as a data table - is what these
  // tests assert, so painting is the one part that may be replaced wholesale.
  resolve: {
    alias: [
      {
        find: /^echarts\/(?:core|charts|components|renderers|features)$/,
        replacement: fileURLToPath(new URL('./src/test/echarts-stub.ts', import.meta.url)),
      },
    ],
  },
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test/test-setup.ts'],
    // React 19 schedules root work on the scheduler's MessageChannel/setImmediate task, and react-dom reads
    // `window.event` inside that callback. Under coverage instrumentation a queued task can outlive the
    // jsdom environment of the file it was scheduled in, so it throws after every assertion has passed and
    // Vitest blames whichever file happened to be running. `test-setup.ts` drains the queue on both sides
    // of the unmount and removed most of these; this guard catches only the residual race, by its exact
    // signature, so any other unhandled error still fails the suite. The queue can surface through either
    // frame - react-dom's own performWorkOnRootViaSchedulerTask or the scheduler's performWorkUntilDeadline -
    // depending on where the task was captured, so both names count as the same race.
    onUnhandledError: (error) => {
      // `error.name`, not `instanceof ReferenceError`: the throw happens inside a test worker, so the
      // constructor comes from that worker's realm and the main-realm check never matches.
      if (
        error.name === 'ReferenceError' &&
        error.message.includes('window is not defined') &&
        ((error.stack ?? '').includes('performWorkOnRootViaSchedulerTask') ||
          (error.stack ?? '').includes('performWorkUntilDeadline'))
      ) {
        return false;
      }
    },
    coverage: {
      provider: 'v8',
      reporter: ['text', 'lcov'],
      include: ['src/**/*.{ts,tsx}'],
      exclude: [
        'src/**/*.test.{ts,tsx}',
        'src/test/**',
        'src/api/api-contract.generated.ts',
        'src/main.tsx',
      ],
      thresholds: {
        // Measured on 2026-12-24: lines 74.81, functions 70.62, statements 74.06,
        // branches 65.58. The floors sit just under that reading and now hold branches at
        // the same 65% line.
        lines: 65,
        functions: 65,
        branches: 65,
        statements: 65,
      },
    },
  },
});
