import { defineConfig, devices } from '@playwright/test'

// Windows 可能把默认端口纳入系统保留范围；显式选择另一端口，不自动复用或跳转。
const portSetting = process.env['CG_E2E_PORT'] ?? '4173'
const PORT = Number(portSetting)
if (!/^[1-9]\d*$/.test(portSetting) || !Number.isSafeInteger(PORT) || PORT > 65_535) {
  throw new Error('CG_E2E_PORT must be an integer between 1 and 65535.')
}
const MEASURED = ['**/tick-stress.spec.ts', '**/long-table.spec.ts']
// Lets environments with a preinstalled Chromium (CI images, sandboxes) skip `playwright install`.
const executablePath = process.env['PLAYWRIGHT_CHROMIUM_EXECUTABLE']

const browser = {
  ...devices['Desktop Chrome'],
  viewport: { width: 1440, height: 900 },
  ...(executablePath === undefined ? {} : { launchOptions: { executablePath } }),
}

export default defineConfig({
  testDir: './tests/e2e',
  // Only *.spec.ts runs; check:e2e-assertions fails on tests declared in any other e2e file.
  testMatch: '**/*.spec.ts',
  fullyParallel: true,
  // One preview server (a single Node process) serves every browser. Past four browsers at once it
  // becomes the bottleneck on a busy machine and pages miss their timeouts at random; the timeouts stay
  // as they are and the parallelism is capped instead.
  workers: 4,
  forbidOnly: true,
  retries: 0,
  // check-test-results.ts reads the JSON report and fails on any test that did not run.
  reporter: [['list'], ['html', { open: 'never' }], ['json', { outputFile: 'test-reports/playwright.json' }]],
  use: {
    baseURL: `http://127.0.0.1:${PORT}`,
    trace: 'retain-on-failure',
    locale: 'zh-CN',
    timezoneId: 'Asia/Shanghai',
  },
  expect: {
    toHaveScreenshot: { maxDiffPixelRatio: 0.001, animations: 'disabled' },
  },
  projects: [
    {
      name: 'chromium',
      testIgnore: MEASURED,
      use: browser,
    },
    {
      // The tests that time the page (long tasks under a burst of ticks, frame gaps while scrolling ten
      // thousand rows) run after everything else and one at a time: next to other browsers they would
      // time the machine's other work as well.
      name: 'measured',
      testMatch: MEASURED,
      dependencies: ['chromium'],
      workers: 1,
      use: browser,
    },
  ],
  webServer: {
    command: `npm run build && npx vite preview --host 127.0.0.1 --port ${PORT} --strictPort`,
    url: `http://127.0.0.1:${PORT}`,
    reuseExistingServer: false,
    timeout: 120_000,
    // The preview server proxies /api and /ws like the dev server. Tests answer what they need from
    // samples; anything else must fail at once rather than reach a backend that happens to run on this
    // machine, whose slow or 401 answers made results depend on it. Nothing listens on port 9.
    env: { CG_API_TARGET: 'http://127.0.0.1:9' },
  },
})
