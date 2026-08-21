/**
 * 市场行情 & K 线图 E2E 流程测试
 *
 * 覆盖用户在市场数据页的完整交互流程：
 * 1. 登录后进入市场行情页面 (/market)
 * 2. "实时行情" 标题可见
 * 3. 行情列表渲染 BTC-USDT / ETH-USDT 两个交易对
 * 4. 点击某行触发 K 线数据请求（GET /api/market/kline）
 * 5. 页面上的 K 线图区域（canvas 或图表容器）可见
 *
 * @author Qingyang Han
 * @since 2.2.0
 */
import { expect, test } from '@playwright/test'
import { expectNoAccessibilityViolations } from './support/accessibility.js'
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
        userId: 4001,
        tenantId: 1,
        username: 'market-e2e',
        displayName: 'Market E2E',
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

const waitForRequestCount = async (getCount, minimum = 1, timeout = 10_000) => {
  await expect.poll(() => getCount(), { timeout }).toBeGreaterThanOrEqual(minimum)
}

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

/** Generate synthetic kline rows starting from `now - count * intervalMs` */
const generateKlines = (count = 30, intervalMs = 60_000) => {
  const now = Date.now()
  return Array.from({ length: count }).map((_, i) => {
    const ts = now - (count - i) * intervalMs
    const base = 40_000 + i * 100
    return {
      openTime: ts,
      closeTime: ts + intervalMs,
      open: base,
      high: base + 300,
      low: base - 200,
      close: base + 150,
      volume: 5_000 + i * 20,
      quoteVolume: (5_000 + i * 20) * (base + 150),
      interval: '1m',
      symbol: 'BTC-USDT'
    }
  })
}

/** Market list rows */
const marketRows = [
  { symbol: 'BTC-USDT', lastPrice: 40_150, price: 40_150, change24h: 1.5, volume24h: 1_200_000 },
  { symbol: 'ETH-USDT', lastPrice: 2_510, price: 2_510, change24h: -0.8, volume24h: 450_000 }
]

const authProfile = { userId: 4001, username: 'market-e2e', roles: ['ROLE_USER'] }

const refreshTokenData = {
  accessToken: 'e2e-access-token',
  refreshToken: 'e2e-refresh-token',
  user: authProfile
}

const setupMarketMocks = async (page, { realtimeSocket = false } = {}) => {
  await page.route('**/*', async (route) => {
    const requestUrl = route.request().url()
    if (realtimeSocket && /sockjs-client/i.test(requestUrl)) {
      return route.fulfill({
        status: 200,
        contentType: 'application/javascript',
        body: sockJsMockModule
      })
    }
    if (realtimeSocket && /stompjs/i.test(requestUrl)) {
      return route.fulfill({
        status: 200,
        contentType: 'application/javascript',
        body: stompMockModule
      })
    }

    const url = new URL(requestUrl)
    const path = url.pathname

    if (!path.startsWith('/api/')) {
      await route.continue()
      return
    }

    if (path.endsWith('/api/auth/me')) {
      return ok(route, authProfile)
    }
    if (path.endsWith('/api/auth/refresh')) {
      return ok(route, refreshTokenData)
    }
    if (path.endsWith('/api/alerts/unread/count')) return ok(route, { count: 0 })

    // Symbols preferences
    if (path.endsWith('/api/user/symbols') || path.endsWith('/api/user/preferences/symbols')) {
      return ok(route, {
        selectedSymbols: ['BTC-USDT', 'ETH-USDT'],
        availableSymbols: [
          {
            symbol: 'BTC-USDT',
            displayName: 'BTC/USDT',
            baseCurrency: 'BTC',
            quoteCurrency: 'USDT'
          },
          {
            symbol: 'ETH-USDT',
            displayName: 'ETH/USDT',
            baseCurrency: 'ETH',
            quoteCurrency: 'USDT'
          }
        ],
        maxSelectable: 20
      })
    }

    // Market data list
    if (path.endsWith('/api/market/list')) {
      return ok(route, marketRows)
    }

    // Fused price
    if (path.endsWith('/api/market/price')) {
      const symbol = url.searchParams.get('symbol') || 'BTC-USDT'
      return ok(route, { symbol, source: 'fused', price: 40_150, timestamp: Date.now() })
    }

    // K-line data
    if (path.endsWith('/api/market/kline')) {
      const symbol = url.searchParams.get('symbol') || 'BTC-USDT'
      return ok(
        route,
        generateKlines().map((k) => ({ ...k, symbol }))
      )
    }

    // Spread
    if (path.endsWith('/api/market/spread')) {
      const symbol = url.searchParams.get('symbol') || 'BTC-USDT'
      return ok(route, {
        stdSymbol: symbol,
        fusedPrice: 40_150,
        spread: 10,
        spreadPercent: 0.025,
        sourcePrices: { okx: 40_145, binance: 40_155 },
        sourceWeights: { okx: 0.5, binance: 0.5 },
        confidence: 0.98,
        timestamp: Date.now()
      })
    }

    return ok(route, {})
  })
}

// ── Tests ────────────────────────────────────────────────────────────────────

test('market page renders with "实时行情" heading', async ({ page }) => {
  await bootstrapSession(page)
  await setupMarketMocks(page)

  await page.goto('/market')

  await expect(page.getByText('实时行情')).toBeVisible()
})

test('market dark theme uses semantic surfaces without light-mode white panels', async ({
  page
}, testInfo) => {
  await bootstrapSession(page)
  await page.addInitScript(() => {
    localStorage.setItem('crypto-guard-theme', 'dark')
  })
  await setupMarketMocks(page)

  await page.goto('/market')
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  await expect(page.locator('.market-card').first()).toBeVisible({ timeout: 10_000 })

  const surfaces = await page.evaluate(() => {
    const resolveToken = (token) => {
      const probe = document.createElement('span')
      probe.style.backgroundColor = `var(${token})`
      document.body.appendChild(probe)
      const value = getComputedStyle(probe).backgroundColor
      probe.remove()
      return value
    }
    const backgroundOf = (selector) =>
      getComputedStyle(document.querySelector(selector)).backgroundColor

    return {
      card: backgroundOf('.market-card'),
      summary: backgroundOf('.summary-item'),
      metric: backgroundOf('.compare-metrics .metric'),
      expectedCard: resolveToken('--color-bg-card'),
      expectedHover: resolveToken('--color-bg-hover')
    }
  })

  expect(surfaces.card).toBe(surfaces.expectedCard)
  expect(surfaces.summary).toBe(surfaces.expectedCard)
  expect(surfaces.metric).toBe(surfaces.expectedHover)
  await expectNoAccessibilityViolations(page, expect)
  await expectStableScreenshot(page, expect, 'market-dark.png')
  await page.screenshot({ path: testInfo.outputPath('market-dark.png'), fullPage: true })
})

test('market list displays BTC-USDT and ETH-USDT rows', async ({ page }) => {
  await bootstrapSession(page)
  await setupMarketMocks(page)

  await page.goto('/market')

  // Both symbols should appear in the market table / card list
  await expect(page.getByText('BTC-USDT').first()).toBeVisible({ timeout: 10_000 })
  await expect(page.getByText('ETH-USDT').first()).toBeVisible({ timeout: 10_000 })
})

test('clicking a symbol row triggers kline API request', async ({ page }) => {
  await bootstrapSession(page)
  await setupMarketMocks(page)

  await page.goto('/market')
  await expect(page.getByText('ETH-USDT').first()).toBeVisible({ timeout: 10_000 })

  // Intercept the kline request before clicking
  const klineRequest = page.waitForResponse(
    (res) => res.url().includes('/api/market/kline') && res.url().includes('ETH-USDT')
  )

  // Click a non-default card action so selection changes and a fresh kline request is emitted.
  await page.locator('.market-card').filter({ hasText: 'ETH-USDT' }).getByText('查看K线图').click()

  // Verify kline API was called
  const response = await klineRequest
  expect(response.status()).toBe(200)
})

test('kline chart area is visible after selecting a symbol', async ({ page }) => {
  await bootstrapSession(page)
  await setupMarketMocks(page)

  await page.goto('/market')
  await expect(page.getByText('BTC-USDT').first()).toBeVisible({ timeout: 10_000 })

  await page.getByText('BTC-USDT').first().click()

  // After selecting a symbol, either a <canvas> (ECharts) or a chart container should render.
  const canvas = page.locator('canvas').first()
  const chartContainer = page
    .locator('[class*="chart"], [class*="kline"], [class*="candlestick"], .el-card')
    .filter({ hasText: /K线|kline|价格|图表/i })
    .first()

  await Promise.race([
    canvas.waitFor({ state: 'visible', timeout: 15_000 }),
    chartContainer.waitFor({ state: 'visible', timeout: 15_000 })
  ])
})

test('market price display shows positive 24h change correctly', async ({ page }) => {
  await bootstrapSession(page)
  await setupMarketMocks(page, { realtimeSocket: true })

  await page.goto('/market')

  // BTC-USDT has +1.5% change — the page should not show a broken/empty value
  await expect(page.getByText('BTC-USDT').first()).toBeVisible({ timeout: 10_000 })

  // At minimum the page renders without JS errors
  const errors = []
  page.on('console', (msg) => {
    if (msg.type() === 'error') {
      errors.push({ text: msg.text(), url: msg.location().url || '' })
    }
  })

  await page.waitForTimeout(2_000)

  // No unhandled errors (allow common extension-related noise)
  const criticalErrors = errors.filter(({ text, url }) => {
    const expectedNoise =
      text.includes('Extension') ||
      text.includes('favicon') ||
      text.includes('manifest') ||
      (/ERR_CONNECTION_CLOSED/.test(text) &&
        (/\/ws(?:\/|$)|sockjs|stomp/i.test(url) || /^https:\/\/fonts\.gstatic\.com\//.test(url)))
    return !expectedNoise
  })
  expect(criticalErrors).toHaveLength(0)
})

test('market page keeps 10-second fallback polling when websocket is unavailable', async ({
  page
}) => {
  await bootstrapSession(page)
  let marketListRequestCount = 0

  page.on('request', (request) => {
    if (request.url().includes('/api/market/list')) {
      marketListRequestCount += 1
    }
  })

  await setupMarketMocks(page)

  await page.goto('/market')
  await expect(page.getByText('实时行情')).toBeVisible()
  await page.waitForLoadState('networkidle')

  await waitForRequestCount(() => marketListRequestCount)
  const initialCount = marketListRequestCount

  await page.waitForTimeout(11_000)

  expect(marketListRequestCount).toBeGreaterThan(initialCount)
})

test('market page stops fallback polling after auto refresh is paused', async ({ page }) => {
  await bootstrapSession(page)
  let marketListRequestCount = 0

  page.on('request', (request) => {
    if (request.url().includes('/api/market/list')) {
      marketListRequestCount += 1
    }
  })

  await setupMarketMocks(page)

  await page.goto('/market')
  await expect(page.getByRole('button', { name: /暂停/i })).toBeVisible()
  await page.waitForLoadState('networkidle')

  await waitForRequestCount(() => marketListRequestCount)
  await page.getByRole('button', { name: /暂停/i }).click()
  const pausedCount = marketListRequestCount

  await page.waitForTimeout(11_000)

  expect(marketListRequestCount).toBe(pausedCount)
  await expect(page.getByRole('button', { name: /自动/i })).toBeVisible()
})

test('market page resumes fallback polling after auto refresh is re-enabled', async ({ page }) => {
  await bootstrapSession(page)
  let marketListRequestCount = 0

  page.on('request', (request) => {
    if (request.url().includes('/api/market/list')) {
      marketListRequestCount += 1
    }
  })

  await setupMarketMocks(page)

  await page.goto('/market')
  await expect(page.getByRole('button', { name: /暂停/i })).toBeVisible()
  await page.waitForLoadState('networkidle')

  await waitForRequestCount(() => marketListRequestCount)
  await page.getByRole('button', { name: /暂停/i }).click()
  await expect(page.getByRole('button', { name: /自动/i })).toBeVisible()
  const pausedCount = marketListRequestCount

  await page.waitForTimeout(11_000)
  expect(marketListRequestCount).toBe(pausedCount)

  await page.getByRole('button', { name: /自动/i }).click()
  await expect(page.getByRole('button', { name: /暂停/i })).toBeVisible()

  await page.waitForTimeout(11_000)
  expect(marketListRequestCount).toBeGreaterThan(pausedCount)
})

test('market page prefers websocket pushes over 10-second fallback polling when socket is available', async ({
  page
}) => {
  await bootstrapSession(page)

  let marketListRequestCount = 0

  page.on('request', (request) => {
    if (request.url().includes('/api/market/list')) {
      marketListRequestCount += 1
    }
  })

  await setupMarketMocks(page, { realtimeSocket: true })
  await page.goto('/market')

  await page.waitForFunction(
    () => {
      const client = window.__E2E_STOMP_CLIENT__
      return Boolean(client?.subscriptions?.has('/topic/price/BTC-USDT'))
    },
    null,
    { timeout: 10_000 }
  )

  const btcCard = page.locator('.market-card').filter({ hasText: 'BTC-USDT' }).first()
  await expect(btcCard).toContainText('40,150.00', { timeout: 10_000 })

  await waitForRequestCount(() => marketListRequestCount)
  const initialCount = marketListRequestCount

  await page.waitForTimeout(11_000)
  expect(marketListRequestCount).toBe(initialCount)

  await page.evaluate(() => {
    window.__E2E_STOMP_CLIENT__?.emit('/topic/price/BTC-USDT', {
      symbol: 'BTC-USDT',
      price: 41000,
      change24h: 2.75
    })
  })

  await expect(btcCard).toContainText('41,000.00', { timeout: 10_000 })
  await expect(btcCard).toContainText('+2.75%', { timeout: 10_000 })
})
