/**
 * Dashboard E2E 测试
 *
 * 覆盖首页仪表盘的关键可见性与交互场景：
 * 1. 输入凭据登录后跳转到 /dashboard
 * 2. 统计卡片（StatCard）正确渲染
 * 3. 数据管道状态栏可见
 * 4. 服务健康灯初始渲染
 * 5. WebSocket 状态 badge 展示
 * 6. 刷新按钮触发重新请求
 *
 * @author Qingyang Han
 * @since 2.2.0
 */
import { expect, test } from '@playwright/test'
import { expectNoAccessibilityViolations } from './support/accessibility.js'
import { installBackendFreeBrowserMocks } from './support/backend-free-browser.js'
import { expectStableScreenshot } from './support/visual-regression.js'

// ── Shared helpers ──────────────────────────────────────────────────────────

const bootstrapSession = async (page) => {
  await page.addInitScript(() => {
    localStorage.setItem('access_token', 'e2e-access-token')
    localStorage.setItem('token', 'e2e-access-token')
    localStorage.setItem('refresh_token', 'e2e-refresh-token')
    localStorage.setItem(
      'user_profile',
      JSON.stringify({
        userId: 9001,
        tenantId: 1,
        username: 'dashboard-e2e',
        displayName: 'Dashboard E2E',
        roles: ['ROLE_ADMIN']
      })
    )
  })
}

const ok = (route, data) =>
  route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: 200, message: 'Success', data })
  })

const waitForRequestCount = async (getCount, minimum = 1, timeout = 10_000) => {
  await expect.poll(() => getCount(), { timeout }).toBeGreaterThanOrEqual(minimum)
}

const mockRealtimeSocketModules = async (page) => {
  await page.route(/sockjs-client/i, (route) =>
    route.fulfill({
      status: 200,
      contentType: 'application/javascript',
      body: `
        export default class SockJS {
          constructor(url) {
            this.url = url
            this.readyState = 1
          }
          close() {
            this.readyState = 3
          }
        }
      `
    })
  )

  await page.route(/stompjs/i, (route) =>
    route.fulfill({
      status: 200,
      contentType: 'application/javascript',
      body: `
        export class Client {
          constructor(options = {}) {
            this.options = options
            this.subscriptions = new Map()
            window.__E2E_STOMP_CLIENT__ = this
          }

          activate() {
            Promise.resolve().then(() => {
              this.options.onConnect?.({})
            })
          }

          deactivate() {
            this.options.onDisconnect?.()
          }

          subscribe(destination, callback) {
            const subscription = {
              destination,
              unsubscribe: () => {
                this.subscriptions.delete(destination)
              }
            }
            this.subscriptions.set(destination, { callback, subscription })
            return subscription
          }

          emit(destination, payload) {
            const entry = this.subscriptions.get(destination)
            if (entry) {
              entry.callback({ body: JSON.stringify(payload) })
            }
          }
        }
      `
    })
  )
}

const marketListData = [
  {
    symbol: 'BTC-USDT',
    price: 65000,
    change24h: 2.5,
    volume24h: 120000,
    high24h: 66000,
    low24h: 64000,
    source: 'okx',
    dqScore: 0.98
  },
  {
    symbol: 'ETH-USDT',
    price: 3500,
    change24h: -1.2,
    volume24h: 85000,
    high24h: 3600,
    low24h: 3450,
    source: 'binance',
    dqScore: 0.95
  }
]

const klineData = Array.from({ length: 5 }, (_, index) => ({
  openTime: `2026-04-17T00:0${index}:00Z`,
  open: 64900 + index * 10,
  high: 65050 + index * 10,
  low: 64850 + index * 10,
  close: 65000 + index * 10,
  volume: 120 + index
}))

const overviewData = {
  kafka: { status: 'healthy', lag: 0, messagesPerSecond: 12.5 },
  flink: { status: 'healthy', processedPerSecond: 8.3 },
  clickhouse: { status: 'healthy', writeLatencyMs: 45 },
  collector: { connected: 3, total: 3 }
}

const dqData = {
  avgScore: 0.98,
  missingRate: 0.01,
  outlierRate: 0.02,
  coverage: 0.99
}

const dqTrendData = Array.from({ length: 4 }, (_, index) => ({
  ts: `2026-04-17T00:0${index}:00Z`,
  avgScore: 0.97 + index * 0.005
}))

const sourceHealthData = {
  globalCoverage: 0.99,
  degradedSymbols: 0,
  healthySymbols: 2,
  activeSymbols: 2,
  expectedSources: 3,
  status: 'RUNNING'
}

const sourceTrendData = Array.from({ length: 4 }, (_, index) => ({
  ts: `2026-04-17T00:0${index}:00Z`,
  global_coverage: 0.97 + index * 0.01
}))

const releaseGateData = {
  status: 'PASS',
  failures: [],
  dqQuarantine: {
    incidentStatus: 'PASS',
    incidentReason: 'stable'
  }
}

const alertsData = {
  records: [
    {
      id: 1,
      symbol: 'BTC-USDT',
      severity: 'CRITICAL',
      isRead: false,
      triggerTime: '2026-04-17T00:03:00Z'
    },
    {
      id: 2,
      symbol: 'ETH-USDT',
      severity: 'HIGH',
      isRead: true,
      triggerTime: '2026-04-17T00:01:00Z'
    }
  ],
  total: 2
}

const unreadAlertCount = { count: 1 }

const authProfile = {
  userId: 9001,
  tenantId: 1,
  username: 'dashboard-e2e',
  displayName: 'Dashboard E2E',
  roles: ['ROLE_ADMIN']
}

const userSymbolsData = {
  selectedSymbols: ['BTC-USDT', 'ETH-USDT']
}

const refreshTokenData = {
  accessToken: 'e2e-access-token',
  refreshToken: 'e2e-refresh-token',
  user: authProfile
}

// ── Fixtures: mock all HTTP calls needed by Dashboard ───────────────────────

const mockDashboardApis = async (page) => {
  await page.route('**/api/auth/me**', (r) => ok(r, authProfile))
  await page.route('**/api/auth/refresh**', (r) => ok(r, refreshTokenData))
  await page.route('**/api/alerts/unread/count**', (r) => ok(r, unreadAlertCount))
  await page.route('**/api/user/symbols**', (r) => ok(r, userSymbolsData))
  await page.route('**/api/market/list**', (r) => ok(r, marketListData))
  await page.route('**/api/market/kline**', (r) => ok(r, klineData))
  await page.route('**/api/monitor/dq/trend**', (r) => ok(r, dqTrendData))
  await page.route('**/api/monitor/dq**', (r) => ok(r, dqData))
  await page.route('**/api/monitor/sources/trend**', (r) => ok(r, sourceTrendData))
  await page.route('**/api/monitor/sources**', (r) => ok(r, sourceHealthData))
  await page.route('**/api/monitor/overview**', (r) => ok(r, overviewData))
  await page.route('**/api/monitor/release-gate**', (r) => ok(r, releaseGateData))
  await page.route('**/api/alerts**', (r) => ok(r, alertsData))
}

// ── Tests ───────────────────────────────────────────────────────────────────

test.describe('Dashboard 首页仪表盘', () => {
  test.beforeEach(async ({ page }) => {
    await bootstrapSession(page)
    await mockDashboardApis(page)
  })

  test('T01 — 直接访问 /dashboard 成功加载页面', async ({ page }) => {
    await page.goto('/dashboard')
    await page.waitForLoadState('networkidle')

    // 页面不应跳转到 /login（已注入 token）
    await expect(page).not.toHaveURL(/login/)
  })

  test('T02 — StatCard / 统计卡片区域可见', async ({ page }) => {
    await page.goto('/dashboard')
    await page.waitForLoadState('networkidle')

    // 统计卡片应存在于 DOM 中（StatCard 渲染 .stat-card 或 .stat-label）
    const statCards = page.locator('.stat-card, .stat-label, .summary-item')
    await expect(statCards.first()).toBeVisible({ timeout: 8000 })
    await expectNoAccessibilityViolations(page, expect)
    await expectStableScreenshot(page, expect, 'dashboard-light.png')
  })

  test('T10 — 暗色运行总览通过 WCAG A/AA 自动审计', async ({ page }) => {
    await page.addInitScript(() => {
      localStorage.setItem('crypto-guard-theme', 'dark')
    })
    await installBackendFreeBrowserMocks(page)
    await page.goto('/dashboard')
    await expect(page.getByRole('heading', { name: '运行总览' })).toBeVisible()
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
    await expectNoAccessibilityViolations(page, expect)
    await expectStableScreenshot(page, expect, 'dashboard-dark.png')
  })

  test('T03 — 数据管道状态栏渲染', async ({ page }) => {
    await page.goto('/dashboard')
    await page.waitForLoadState('networkidle')

    // DataPipelineBar 或 pipeline 相关容器可见
    const pipelineBar = page.locator(
      '[class*="pipeline"], [class*="data-flow"], [class*="service-status"]'
    )
    await expect(pipelineBar.first()).toBeVisible({ timeout: 8000 })
  })

  test('T04 — 服务健康状态区域展示', async ({ page }) => {
    await page.goto('/dashboard')
    await page.waitForLoadState('networkidle')

    // 健康指示灯 class 以 "dot-" 开头
    const healthDots = page.locator('[class*="dot-"], [class*="health"], [class*="status-dot"]')
    await expect(healthDots.first()).toBeVisible({ timeout: 8000 })
  })

  test('T05 — BTC 核心卡片展示后端实时价格', async ({ page }) => {
    await page.goto('/dashboard')
    await page.waitForLoadState('networkidle')

    const btcCard = page.locator('.btc-card')
    await expect(btcCard).toContainText('BTC', { timeout: 10000 })
    await expect(btcCard).toContainText('65,000.00', { timeout: 10000 })
  })

  test('T06 — 手动刷新触发重新请求', async ({ page }) => {
    const requestUrls = []
    page.on('request', (req) => {
      if (req.url().includes('/api/')) requestUrls.push(req.url())
    })

    await page.goto('/dashboard')
    await page.waitForLoadState('networkidle')

    const initialCount = requestUrls.length
    const refreshBtn = page.locator('button').filter({ hasText: /刷新|Refresh/i })
    if ((await refreshBtn.count()) > 0) {
      await refreshBtn.first().click()
      await page.waitForTimeout(1000)
      expect(requestUrls.length).toBeGreaterThan(initialCount)
    }
  })

  test('T07 — WebSocket 不可用时 market 与 kline 保持 10 秒 fallback 轮询', async ({ page }) => {
    let marketListRequests = 0
    let klineRequests = 0

    page.on('request', (req) => {
      const url = req.url()
      if (url.includes('/api/market/list')) marketListRequests += 1
      if (url.includes('/api/market/kline')) klineRequests += 1
    })

    await page.goto('/dashboard')
    await page.waitForLoadState('networkidle')

    await waitForRequestCount(() => marketListRequests)
    await waitForRequestCount(() => klineRequests)
    const initialMarketRequests = marketListRequests
    const initialKlineRequests = klineRequests

    await page.waitForTimeout(11_000)

    expect(marketListRequests).toBeGreaterThan(initialMarketRequests)
    expect(klineRequests).toBeGreaterThan(initialKlineRequests)
  })

  test('T08 — 数据流概览保持 2 秒级高频刷新', async ({ page }) => {
    let overviewRequests = 0

    page.on('request', (req) => {
      if (req.url().includes('/api/monitor/overview')) {
        overviewRequests += 1
      }
    })

    await page.goto('/dashboard')
    await page.waitForLoadState('networkidle')

    await waitForRequestCount(() => overviewRequests)
    const initialOverviewRequests = overviewRequests

    await page.waitForTimeout(5_500)

    expect(overviewRequests).toBeGreaterThan(initialOverviewRequests + 1)
  })

  test('T09 — WebSocket 在线时停止 10 秒 fallback 轮询并消费 BTC 推送价格', async ({ page }) => {
    let marketListRequests = 0
    let klineRequests = 0

    await mockRealtimeSocketModules(page)

    page.on('request', (req) => {
      const url = req.url()
      if (url.includes('/api/market/list')) marketListRequests += 1
      if (url.includes('/api/market/kline')) klineRequests += 1
    })

    await page.goto('/dashboard')
    await page.waitForLoadState('networkidle')

    const btcCard = page.locator('.btc-card')
    await expect(btcCard).toContainText('65,000.00', { timeout: 10000 })

    await waitForRequestCount(() => marketListRequests)
    await waitForRequestCount(() => klineRequests)
    const initialMarketRequests = marketListRequests
    const initialKlineRequests = klineRequests

    await page.waitForTimeout(11_000)

    expect(marketListRequests).toBe(initialMarketRequests)
    expect(klineRequests).toBe(initialKlineRequests)

    await page.evaluate(() => {
      window.__E2E_STOMP_CLIENT__?.emit('/topic/price/BTC-USDT', {
        symbol: 'BTC-USDT',
        price: 66666.66,
        change24h: 4.56
      })
    })

    await expect(btcCard).toContainText('66,666.66', { timeout: 10000 })
    await expect(btcCard).toContainText('+4.56%', { timeout: 10000 })
  })
})
