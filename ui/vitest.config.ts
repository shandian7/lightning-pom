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
        // Measured on 2026-11-12: lines 53.7, functions 52.31, statements 53.2, branches 49.43.
        // The floor sits just under that (M5): its job is to notice a regression, not to demand a number
        // the current suite does not earn. Raising it is a separate, deliberate change.
        lines: 50,
        functions: 50,
        branches: 45,
        statements: 50,
      },
    },
  },
});
