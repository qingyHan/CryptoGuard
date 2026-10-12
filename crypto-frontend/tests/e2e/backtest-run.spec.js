/**
 * 策略回测 E2E 流程测试
 *
 * 覆盖用户完整回测流程：
 * 1. 登录后进入回测页面
 * 2. 参数配置表单可见且可交互
 * 3. 提交 MACD 回测 → POST /api/backtests/runs 拦截并返回 mock
 * 4. 回测结果摘要（收益率、夏普率、交易次数）渲染到页面
 * 5. 权益曲线区域（equity chart）可见
 */
import { expect, test } from '@playwright/test'

test.beforeEach(async ({ page }) => {
  const errors = []
  page.on('pageerror', (error) => errors.push(error.message))
  page.on('console', (message) => {
    if (message.type() === 'error') errors.push(message.text())
  })
  page.__backtestErrors = errors
})

test.afterEach(async ({ page }) => {
  if (new URL(page.url()).pathname === '/backtest')
    await expect(page.locator('.run-history-card')).toHaveAttribute('data-state', 'empty')
  expect(page.__backtestErrors).toEqual([])
})

// ── Shared helpers ──────────────────────────────────────────────────────────

const bootstrapSession = async (page) => {
  await page.addInitScript(() => {
    localStorage.setItem('access_token', 'e2e-access-token')
    localStorage.setItem('token', 'e2e-access-token')
    localStorage.setItem(
      'user_profile',
      JSON.stringify({
        userId: 3001,
        tenantId: 1,
        username: 'backtest-e2e',
        displayName: 'Backtest E2E',
        roles: ['ROLE_USER']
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

const sockJsMockModule = `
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

const stompMockModule = `
  export class Client {
    constructor(options = {}) {
      this.options = options
      this.subscriptions = new Map()
    }
    activate() {
      Promise.resolve().then(() => this.options.onConnect?.({}))
    }
    deactivate() {
      this.options.onDisconnect?.()
    }
    subscribe(destination, callback) {
      const subscription = { destination, unsubscribe: () => this.subscriptions.delete(destination) }
      this.subscriptions.set(destination, { callback, subscription })
      return subscription
    }
  }
`

const refreshResponseData = {
  accessToken: 'e2e-access-token'
}

/** Mock run-ID returned for every POST /api/backtests/runs */
const MOCK_RUN_ID = 'e2e0abc123def4567890abc123def456'
const MOCK_PAPER_ACCOUNT_ID = 'paper-source-e2e-123'

/** Equity curve data (20 points) */
const mockEquity = Array.from({ length: 20 }).map((_, i) => ({
  timestamp: Date.now() - (20 - i) * 60_000,
  equity: 10_000 + i * 50,
  price: 100 + i * 0.5
}))

/** Trade list (3 trades) */
const mockTrades = [
  {
    openTime: Date.now() - 5_000,
    closeTime: Date.now() - 4_000,
    symbol: 'BTC-USDT',
    side: 'BUY',
    pnl: 150,
    returnRate: 0.015
  },
  {
    openTime: Date.now() - 3_000,
    closeTime: Date.now() - 2_000,
    symbol: 'BTC-USDT',
    side: 'SELL',
    pnl: -50,
    returnRate: -0.005
  },
  {
    openTime: Date.now() - 1_000,
    closeTime: Date.now() - 500,
    symbol: 'BTC-USDT',
    side: 'BUY',
    pnl: 200,
    returnRate: 0.02
  }
]

const mockBacktestResult = {
  runId: MOCK_RUN_ID,
  symbol: 'BTC-USDT',
  strategy: 'MACD',
  totalReturn: 3.0,
  maxDrawdown: 1.5,
  sharpeRatio: 1.8,
  sortinoRatio: 2.1,
  calmarRatio: 1.2,
  profitFactor: 2.0,
  finalCapital: 10300,
  totalFees: 15.0,
  totalSlippage: 5.0,
  totalTrades: 3,
  winningTrades: 2,
  losingTrades: 1,
  engineMode: 'BAR',
  equityCurve: mockEquity,
  trades: mockTrades
}

const setupBacktestMocks = async (page) => {
  await page.route('**/*', async (route) => {
    const requestUrl = route.request().url()
    if (/sockjs-client/i.test(requestUrl)) {
      return route.fulfill({
        status: 200,
        contentType: 'application/javascript',
        body: sockJsMockModule
      })
    }
    if (/stompjs/i.test(requestUrl)) {
      return route.fulfill({
        status: 200,
        contentType: 'application/javascript',
        body: stompMockModule
      })
    }

    const url = new URL(requestUrl)
    const path = url.pathname
    const method = route.request().method().toUpperCase()

    if (path.startsWith('/ws/info')) {
      return ok(route, {
        websocket: false,
        origins: ['*:*'],
        cookie_needed: false,
        entropy: 1
      })
    }
    if (!path.startsWith('/api/')) {
      await route.continue()
      return
    }

    if (path.endsWith('/api/auth/refresh')) return ok(route, refreshResponseData)
    if (path.endsWith('/api/auth/me'))
      return ok(route, { userId: 3001, username: 'backtest-e2e', roles: ['ROLE_USER'] })
    if (path.endsWith('/api/alerts/unread/count')) return ok(route, 2)
    if (path === '/api/analysis/backtest/runs/recent' && method === 'GET') return ok(route, [])
    if (path.endsWith('/api/user/symbols') || path.endsWith('/api/user/preferences/symbols')) {
      return ok(route, {
        selectedSymbols: ['BTC-USDT', 'ETH-USDT'],
        availableSymbols: [
          {
            symbol: 'BTC-USDT',
            displayName: 'BTC-USDT',
            baseCurrency: 'BTC',
            quoteCurrency: 'USDT'
          },
          {
            symbol: 'ETH-USDT',
            displayName: 'ETH-USDT',
            baseCurrency: 'ETH',
            quoteCurrency: 'USDT'
          }
        ],
        maxSelectable: 20
      })
    }
    // POST /api/backtests/runs → return mock runId + summary
    if (path.endsWith('/api/backtests/runs') && method === 'POST') {
      return ok(route, {
        runId: MOCK_RUN_ID,
        status: 'COMPLETED',
        totalReturn: mockBacktestResult.totalReturn,
        maxDrawdown: mockBacktestResult.maxDrawdown,
        sharpeRatio: mockBacktestResult.sharpeRatio,
        sortinoRatio: mockBacktestResult.sortinoRatio,
        calmarRatio: mockBacktestResult.calmarRatio,
        profitFactor: mockBacktestResult.profitFactor,
        finalCapital: mockBacktestResult.finalCapital,
        totalFees: mockBacktestResult.totalFees,
        totalSlippage: mockBacktestResult.totalSlippage,
        totalTrades: mockBacktestResult.totalTrades,
        engineMode: 'BAR',
        dataSource: 'KLINE',
        dataVersion: 'v2'
      })
    }
    if (
      path.endsWith(`/api/backtests/runs/${MOCK_RUN_ID}/paper-trading-account`) &&
      method === 'POST'
    ) {
      const payload = route.request().postData()
      if (payload) {
        throw new Error('source-account creation must not send a browser-controlled payload')
      }
      return ok(route, {
        accountId: MOCK_PAPER_ACCOUNT_ID,
        advisoryOnly: true,
        feedMode: 'REALTIME',
        sourceBacktestRunId: MOCK_RUN_ID,
        sourceDataVersion: 'canonical-v1',
        sourceCodeVersion: 'build-e2e',
        symbol: 'BTC-USDT',
        strategyType: 'MACD',
        interval: '1m',
        initialCash: 10000,
        result: { totalReturn: 0, finalCapital: 10000, trades: [] }
      })
    }
    if (path.endsWith(`/api/paper-trading/accounts/${MOCK_PAPER_ACCOUNT_ID}`) && method === 'GET') {
      return ok(route, {
        accountId: MOCK_PAPER_ACCOUNT_ID,
        advisoryOnly: true,
        feedMode: 'REALTIME',
        sourceBacktestRunId: MOCK_RUN_ID,
        sourceDataVersion: 'canonical-v1',
        sourceCodeVersion: 'build-e2e',
        symbol: 'BTC-USDT',
        strategyType: 'MACD',
        interval: '1m',
        initialCash: 10000,
        result: { totalReturn: 0, finalCapital: 10000, trades: [] }
      })
    }
    // GET /api/backtests/runs/:runId
    if (path.match(/\/api\/backtests\/runs\/[^/]+$/) && method === 'GET') {
      return ok(route, mockBacktestResult)
    }
    // GET /api/backtests/runs/:runId/equity
    if (path.match(/\/api\/backtests\/runs\/[^/]+\/equity$/)) {
      return ok(route, mockEquity)
    }
    // GET /api/backtests/runs/:runId/trades
    if (path.match(/\/api\/backtests\/runs\/[^/]+\/trades$/)) {
      return ok(route, mockTrades)
    }
    // Strategies list
    if (path.endsWith('/backtests/strategies')) {
      return ok(route, ['MACD', 'RSI', 'BOLLINGER', 'KDJ'])
    }

    return ok(route, {})
  })
}

// ── Tests ────────────────────────────────────────────────────────────────────

test('backtest page renders parameter configuration form', async ({ page }) => {
  await bootstrapSession(page)
  await setupBacktestMocks(page)

  await page.goto('/backtest')

  // Page main heading
  await expect(page.getByRole('heading', { name: '策略回测' })).toBeVisible()
  // Parameter config card
  await expect(page.getByText('回测参数配置')).toBeVisible()
})

test('backtest form shows strategy selector with MACD option', async ({ page }) => {
  await bootstrapSession(page)
  await setupBacktestMocks(page)

  await page.goto('/backtest')

  await page.getByRole('combobox', { name: '回测策略' }).press('Enter')
  await expect(page.getByRole('option', { name: 'MACD', exact: true })).toBeVisible()
})

test('submitting backtest POST request shows result card with key metrics', async ({ page }) => {
  await bootstrapSession(page)
  await setupBacktestMocks(page)

  await page.goto('/backtest')
  await expect(page.getByText('回测参数配置')).toBeVisible()

  // Wait for the run button to appear; text may vary ("开始回测" or "运行" etc.)
  const runButton = page.getByRole('button', { name: /回测|运行|开始/i })
  await expect(runButton).toBeVisible({ timeout: 8_000 })

  // Intercept the POST to /api/backtests/runs
  const runRequest = page.waitForResponse(
    (res) => res.url().includes('/api/backtests/runs') && res.request().method() === 'POST'
  )

  await runButton.click()
  await runRequest

  // After a successful backtest, the result section (total return or sharpe) should appear.
  // The front-end typically renders totalReturn as a percentage string like "3.00%" or the metric header.
  await expect(page.locator('.card-title').filter({ hasText: '回测结果统计' })).toBeVisible({
    timeout: 15_000
  })
  await expect(page.locator('.stat-label').filter({ hasText: '总收益率' })).toBeVisible()
  await expect(page.locator('.stat-label').filter({ hasText: '夏普比率' })).toBeVisible()
  for (const [label, value] of [
    ['总收益率', '3.00%'],
    ['夏普比率', '1.80'],
    ['交易次数', '3']
  ]) {
    await expect(
      page
        .locator('.stat-card')
        .filter({ has: page.getByText(label, { exact: true }) })
        .locator('.stat-value')
    ).toHaveText(value)
  }
})

test('backtest result creates a server-backed paper account and shows source disclosure', async ({
  page
}) => {
  await bootstrapSession(page)
  await setupBacktestMocks(page)

  await page.goto('/backtest')
  const runButton = page.getByRole('button', { name: /回测|运行|开始/i })
  await expect(runButton).toBeVisible({ timeout: 8_000 })
  await runButton.click()
  await expect(page.getByRole('button', { name: '在模拟盘中继续观察' })).toBeVisible({
    timeout: 15_000
  })

  const sourceAccountRequest = page.waitForRequest(
    (request) =>
      request.url().includes(`/api/backtests/runs/${MOCK_RUN_ID}/paper-trading-account`) &&
      request.method() === 'POST'
  )
  await page.getByRole('button', { name: '在模拟盘中继续观察' }).click()
  const request = await sourceAccountRequest

  expect(request.postData()).toBeNull()
  await expect(page).toHaveURL(new RegExp(`/paper-trading\\?accountId=${MOCK_PAPER_ACCOUNT_ID}$`))
  await expect(page.getByText(`来源回测 ${MOCK_RUN_ID.slice(0, 12)}`)).toBeVisible()
  await expect(page.getByText('数据版本 canonical-v1')).toBeVisible()
  await expect(
    page.getByText('仅模拟；历史回测不代表未来表现；不会发送真实交易指令。')
  ).toBeVisible()
})

test('backtest result equity chart section is rendered after run', async ({ page }) => {
  await bootstrapSession(page)
  await setupBacktestMocks(page)

  await page.goto('/backtest')
  await expect(page.getByText('回测参数配置')).toBeVisible()

  const runButton = page.getByRole('button', { name: /回测|运行|开始/i })
  await expect(runButton).toBeVisible({ timeout: 8_000 })

  const runRequest = page.waitForResponse(
    (res) => res.url().includes('/api/backtests/runs') && res.request().method() === 'POST'
  )

  await runButton.click()
  await runRequest

  const equitySection = page.locator('.backtest-result-panel .el-card').filter({
    has: page.getByText('收益曲线', { exact: true })
  })
  await expect(equitySection.locator('canvas')).toBeVisible()
})
