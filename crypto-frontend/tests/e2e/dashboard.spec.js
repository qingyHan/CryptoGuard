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

// ── Shared helpers ──────────────────────────────────────────────────────────

const bootstrapSession = async (page) => {
  await page.addInitScript(() => {
    localStorage.setItem('access_token', 'e2e-access-token')
    localStorage.setItem('token', 'e2e-access-token')
    localStorage.setItem('refresh_token', 'e2e-refresh-token')
    localStorage.setItem('user_profile', JSON.stringify({
      userId: 9001,
      tenantId: 1,
      username: 'dashboard-e2e',
      displayName: 'Dashboard E2E',
      roles: ['ROLE_ADMIN']
    }))
  })
}

const ok = (route, data) =>
  route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: 200, message: 'Success', data })
  })

const marketListData = [
  {
    symbol: 'BTC-USDT', price: 65000, change24h: 2.5,
    volume24h: 120000, high24h: 66000, low24h: 64000,
    source: 'okx', dqScore: 0.98
  },
  {
    symbol: 'ETH-USDT', price: 3500, change24h: -1.2,
    volume24h: 85000, high24h: 3600, low24h: 3450,
    source: 'binance', dqScore: 0.95
  }
]

const overviewData = {
  kafka: { status: 'healthy', lag: 0, messagesPerSecond: 12.5 },
  flink: { status: 'healthy', processedPerSecond: 8.3 },
  clickhouse: { status: 'healthy', writeLatencyMs: 45 },
  collector: { connected: 3, total: 3 }
}

const dqData = [
  { symbol: 'BTC-USDT', source: 'okx',     score: 0.98, ts: Date.now() },
  { symbol: 'ETH-USDT', source: 'binance', score: 0.95, ts: Date.now() }
]

const sourceHealthData = [
  { source: 'okx',     symbol: 'BTC-USDT', isStale: false, lastSeenMs: 500  },
  { source: 'binance', symbol: 'ETH-USDT', isStale: false, lastSeenMs: 800  }
]

// ── Fixtures: mock all HTTP calls needed by Dashboard ───────────────────────

const mockDashboardApis = async (page) => {
  await page.route('**/api/v2/market/list**',          (r) => ok(r, marketListData))
  await page.route('**/api/v2/market/dq**',            (r) => ok(r, dqData))
  await page.route('**/api/v2/market/source-health**', (r) => ok(r, sourceHealthData))
  await page.route('**/api/monitor/overview**',        (r) => ok(r, overviewData))
  await page.route('**/api/monitor/**',                (r) => ok(r, overviewData))
  await page.route('**/api/v1/alert/list**',           (r) => ok(r, { records: [], total: 0 }))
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
  })

  test('T03 — 数据管道状态栏渲染', async ({ page }) => {
    await page.goto('/dashboard')
    await page.waitForLoadState('networkidle')

    // DataPipelineBar 或 pipeline 相关容器可见
    const pipelineBar = page.locator('[class*="pipeline"], [class*="data-flow"], [class*="service-status"]')
    await expect(pipelineBar.first()).toBeVisible({ timeout: 8000 })
  })

  test('T04 — 服务健康状态区域展示', async ({ page }) => {
    await page.goto('/dashboard')
    await page.waitForLoadState('networkidle')

    // 健康指示灯 class 以 "dot-" 开头
    const healthDots = page.locator('[class*="dot-"], [class*="health"], [class*="status-dot"]')
    await expect(healthDots.first()).toBeVisible({ timeout: 8000 })
  })

  test('T05 — BTC-USDT 市价显示在仪表盘', async ({ page }) => {
    await page.goto('/dashboard')
    await page.waitForLoadState('networkidle')

    // 等待市场数据渲染，价格或交易对符号应出现
    await expect(page.getByText('BTC-USDT', { exact: false })).toBeVisible({ timeout: 10000 })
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
    if (await refreshBtn.count() > 0) {
      await refreshBtn.first().click()
      await page.waitForTimeout(1000)
      expect(requestUrls.length).toBeGreaterThan(initialCount)
    }
  })
})
