import { fileURLToPath, URL } from 'node:url'

import babel from '@rolldown/plugin-babel'
import tailwindcss from '@tailwindcss/vite'
import { tanstackRouter } from '@tanstack/router-plugin/vite'
import react, { reactCompilerPreset } from '@vitejs/plugin-react'
import { defineConfig } from 'vitest/config'

const API_TARGET = process.env['CG_API_TARGET'] ?? 'http://127.0.0.1:18080'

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
  },
  test: {
    // check-test-results.ts reads this report and fails on any test that did not run.
    reporters: ['default', 'json'],
    outputFile: { json: './test-reports/vitest.json' },
    restoreMocks: true,
    unstubGlobals: true,
    unstubEnvs: true,
    projects: [
      {
        extends: true,
        test: {
          name: 'app',
          environment: 'jsdom',
          include: ['tests/app/**/*.test.{ts,tsx}', 'tests/support/**/*.test.{ts,tsx}'],
          setupFiles: [
            './scripts/lib/vitest-guards.ts',
            './tests/support/setup.ts',
            './scripts/lib/vitest-matchers-guard.ts',
          ],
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
        'scripts/{lib/*,checks/red-line-rules,checks/ast-red-line-rules,checks/ast-scope,checks/queries-exports,checks/semantic-marks,checks/class-candidates,checks/class-lists,checks/test-tampering,checks/named-colours,checks/test-results,checks/palette,checks/palette-audit,checks/colour-science,checks/e2e-assertions,contracts/endpoint-*,perf/bundle-budget}.ts':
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
