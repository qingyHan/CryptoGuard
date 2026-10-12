import { defineConfig, devices } from '@playwright/test'

// 真实 API 只接受已配置的开发来源；模拟回归继续使用隔离端口。
const e2ePort =
  process.env.PLAYWRIGHT_PORT || (process.env.REAL_RUNTIME_SMOKE === 'true' ? '5173' : '38075')
const e2eBaseUrl = `http://127.0.0.1:${e2ePort}`
const configuredWorkers = Number.parseInt(process.env.PLAYWRIGHT_WORKERS || '', 10)
// Windows 下 Vite 开发服务器并发承载浏览器 worker 时，偶发动态模块请求中断。
// 默认串行以保证本地回归稳定；Mac/Linux 保持 Playwright 默认值，CI 也可显式覆盖。
const workers =
  Number.isInteger(configuredWorkers) && configuredWorkers > 0
    ? configuredWorkers
    : process.platform === 'win32'
      ? 1
      : undefined

export default defineConfig({
  testDir: './tests/e2e',
  workers,
  timeout: 60_000,
  expect: {
    timeout: 10_000,
    toHaveScreenshot: {
      // 复用同一份经审批的 Chromium 基线；测试 helper 已为 Windows/macOS 字体栅格
      // 差异保留小比例阈值，避免按操作系统复制三套无法共同审查的图片。
      pathTemplate: '{testDir}/{testFilePath}-snapshots/{arg}-{projectName}{ext}'
    }
  },
  reporter: [['list']],
  use: {
    baseURL: e2eBaseUrl,
    headless: true,
    trace: 'on-first-retry'
  },
  webServer: {
    command: `npm run dev -- --host 127.0.0.1 --port ${e2ePort} --strictPort`,
    url: e2eBaseUrl,
    reuseExistingServer: true,
    timeout: 120_000
  },
  projects: [
    {
      name: 'chromium',
      use: {
        ...devices['Desktop Chrome']
      }
    }
  ]
})
