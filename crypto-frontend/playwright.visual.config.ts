/**
 * Visual regression. Screenshots differ with fonts and rasterisation, so they are taken only inside
 * the official Playwright image (`npm run test:visual`, scripts/visual/run.ts), against the built site.
 * The baselines live in tests/visual/__screenshots__; replacing them (`npm run test:visual:update`) is a
 * reviewed change: the new images are looked at and approved by a person before they are committed.
 */
import { defineConfig, devices } from '@playwright/test'

const PORT = 4180

export default defineConfig({
  testDir: './tests/visual',
  testMatch: '**/*.spec.ts',
  snapshotPathTemplate: '{testDir}/__screenshots__/{arg}{ext}',
  fullyParallel: true,
  workers: 2,
  forbidOnly: true,
  retries: 0,
  // The same report path as the end-to-end run, read (and removed) by check-test-results.ts after each.
  reporter: [['list'], ['json', { outputFile: 'test-reports/playwright.json' }]],
  use: {
    ...devices['Desktop Chrome'],
    baseURL: `http://127.0.0.1:${String(PORT)}`,
    viewport: { width: 1440, height: 900 },
    locale: 'zh-CN',
    timezoneId: 'Asia/Shanghai',
    reducedMotion: 'reduce',
  },
  expect: {
    // Identical environment, identical pixels: a tiny allowance for anti-aliasing only.
    toHaveScreenshot: { maxDiffPixelRatio: 0.002, animations: 'disabled', caret: 'hide' },
  },
  webServer: {
    command: `node scripts/visual/serve-dist.ts ${String(PORT)}`,
    url: `http://127.0.0.1:${String(PORT)}`,
    reuseExistingServer: false,
    timeout: 30_000,
  },
})
