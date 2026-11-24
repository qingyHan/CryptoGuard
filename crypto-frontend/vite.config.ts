import { fileURLToPath, URL } from 'node:url'

import babel from '@rolldown/plugin-babel'
import tailwindcss from '@tailwindcss/vite'
import { tanstackRouter } from '@tanstack/router-plugin/vite'
import react, { reactCompilerPreset } from '@vitejs/plugin-react'
import type { Plugin } from 'vite'
import { playwright } from '@vitest/browser-playwright'
import { defineConfig } from 'vitest/config'

import { keepWeights, PHOSPHOR_DEFS } from './scripts/build/phosphor-weights.ts'
import { applyAppearance } from './src/shared/lib/storage/appearance.ts'

const API_TARGET = process.env['CG_API_TARGET'] ?? 'http://127.0.0.1:18080'

/**
 * Runs the stored appearance before the first frame: the same function the application calls at
 * runtime, inlined at the end of <head> (after the charset declaration, which must come within the
 * first 1024 bytes) so the page is painted in the user's theme from the start. index.html
 * itself holds no script (red line no-inline-script); this is the only one, and it is type-checked
 * and tested as part of src/shared/lib/storage.
 */
function firstFrameAppearance(): Plugin {
  return {
    name: 'cryptoguard:first-frame-appearance',
    transformIndexHtml: () => [{ tag: 'script', children: `(${applyAppearance.toString()})()`, injectTo: 'head' }],
  }
}

/** Leaves out of each Phosphor icon the weights the application never draws (scripts/build/phosphor-weights.ts). */
function phosphorWeights(): Plugin {
  return {
    name: 'cryptoguard:phosphor-weights',
    enforce: 'pre',
    transform: (code, id) => (PHOSPHOR_DEFS.test(id) ? { code: keepWeights(code), map: null } : undefined),
  }
}

export default defineConfig({
  plugins: [
    tanstackRouter({
      target: 'react',
      routesDirectory: './src/routes',
      generatedRouteTree: './src/app/route-tree.gen.ts',
      autoCodeSplitting: true,
    }),
    react(),
    babel({ presets: [reactCompilerPreset()] }),
    tailwindcss(),
    firstFrameAppearance(),
    phosphorWeights(),
  ],
  resolve: {
    alias: {
      '@test': fileURLToPath(new URL('./tests/support', import.meta.url)),
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  server: {
    port: 5173,
    proxy: {
      '/api': { target: API_TARGET, changeOrigin: true },
      '/ws': { target: API_TARGET.replace(/^http/, 'ws'), ws: true, changeOrigin: true },
    },
  },
  build: {
    target: 'es2023',
    sourcemap: false,
    manifest: true,
    // The libraries every first screen loads ship as one file. Left to itself, the bundler moves the part
    // of TanStack Query that the entry shares with the pages' query hooks into a file of its own once
    // three pages read data, and each extra first-screen file costs its own compression overhead. One
    // file also keeps its name across releases that change only application code.
    rolldownOptions: {
      output: {
        codeSplitting: {
          groups: [
            {
              name: 'vendor',
              tags: ['$initial'],
              test: /node_modules/,
            },
            {
              // Shared boot code ships together instead of paying for several tiny compressed files.
              name: 'bootstrap',
              tags: ['$initial'],
              test: /[/\\]src[/\\]/,
            },
          ],
        },
      },
    },
  },
  test: {
    // check-test-results.ts reads this report and fails on any test that did not run.
    reporters: ['default', 'json'],
    outputFile: { json: './test-reports/vitest.json' },
    restoreMocks: true,
    // The component tests render the whole route tree in jsdom; with a worker per core they starve each
    // other and slow tests cross the 5-second limit, as the end-to-end tests did. Half the cores keeps
    // every file well inside it; no test's limit is raised.
    maxWorkers: '50%',
    unstubGlobals: true,
    unstubEnvs: true,
    projects: [
      {
        extends: true,
        test: {
          name: 'app',
          environment: 'jsdom',
          // A component test may wait several times for the page (each wait up to three seconds, see
          // tests/support/setup.ts); on a full run with coverage the default five seconds is not enough.
          testTimeout: 15_000,
          include: ['tests/app/**/*.test.{ts,tsx}', 'tests/support/**/*.test.{ts,tsx}'],
          setupFiles: [
            './scripts/lib/vitest-guards.ts',
            // Before anything loads react-dom: it installs the React DevTools hook commit-watching tests read.
            './tests/support/react-commits.ts',
            './tests/support/setup.ts',
            './scripts/lib/vitest-matchers-guard.ts',
          ],
        },
      },
      {
        // What only a real browser shows: layout, measured sizes, pointer drags. Chromium, headless.
        extends: true,
        test: {
          name: 'browser',
          // Bind the browser project's API before opening its first page; keep it on loopback.
          api: { host: '127.0.0.1' },
          include: ['tests/browser/**/*.test.{ts,tsx}'],
          setupFiles: ['./scripts/lib/vitest-guards.ts', './scripts/lib/vitest-matchers-guard.ts'],
          browser: {
            enabled: true,
            provider: playwright(),
            headless: true,
            instances: [{ browser: 'chromium' }],
          },
        },
      },
      {
        extends: true,
        test: {
          name: 'scripts',
          environment: 'node',
          setupFiles: ['./scripts/lib/vitest-guards.ts', './scripts/lib/vitest-matchers-guard.ts'],
          include: ['tests/scripts/**/*.test.ts'],
        },
      },
    ],
    coverage: {
      provider: 'v8',
      include: ['src/**/*.{ts,tsx}', 'scripts/**/*.ts'],
      exclude: ['src/app/route-tree.gen.ts'],
      reporter: ['text-summary', 'json-summary'],
      // docs/frontend-rebuild/05-工程规范.md §6.3: business rules are held to the highest bar.
      thresholds: {
        // perFile: a new, untested file cannot hide behind the average of well-tested neighbours.
        'src/domains/*/model/**': { lines: 95, statements: 95, functions: 95, branches: 90, perFile: true },
        'src/shared/lib/**': { lines: 90, statements: 90, functions: 90, branches: 85, perFile: true },
        'src/shared/ui/**': { lines: 90, statements: 90, functions: 90, branches: 85, perFile: true },
        'scripts/{lib/*,checks/red-line-rules,checks/ast-red-line-rules,checks/ast-scope,checks/queries-exports,checks/semantic-marks,checks/class-candidates,checks/class-lists,checks/test-tampering,checks/named-colours,checks/test-results,checks/palette,checks/palette-audit,checks/colour-science,checks/e2e-assertions,contracts/behaviour-map,contracts/endpoint-*,contracts/topic-reconcile,perf/bundle-budget}.ts':
          {
            lines: 90,
            statements: 90,
            functions: 90,
            branches: 85,
            perFile: true,
          },
      },
    },
  },
})
