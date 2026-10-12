import { expect, test } from '@playwright/test'

const contractErrors = new WeakMap()
test.beforeEach(async ({ page }) => {
  const errors = []
  contractErrors.set(page, errors)
  page.on('console', (message) => {
    if (/(响应.*(?:无效|格式)|接口返回空数据或无效结构)/.test(message.text()))
      errors.push(message.text())
  })
})
test.afterEach(async ({ page }) => {
  expect(contractErrors.get(page)).toEqual([])
})

const defaultAvailableSymbols = ['BTC-USDT', 'ETH-USDT', 'BNB-USDT', 'SOL-USDT']
const defaultQuoteCurrencies = ['USDT', 'USDC', 'BTC', 'ETH']
const refreshResponseData = {
  accessToken: 'e2e-access-token'
}

const bootstrapSession = async (page, roles) => {
  await page.addInitScript(
    ({ profileRoles }) => {
      localStorage.setItem('access_token', 'e2e-access-token')
      localStorage.setItem('token', 'e2e-access-token')
      localStorage.setItem(
        'user_profile',
        JSON.stringify({
          userId: 2001,
          tenantId: 1,
          username: 'e2e-user',
          displayName: 'E2E User',
          roles: profileRoles
        })
      )
    },
    { profileRoles: roles }
  )
}

const setupApiMocks = async (page, roles, initialSelected = ['BTC-USDT', 'ETH-USDT']) => {
  const state = {
    selectedSymbols: [...initialSelected],
    availableSymbols: [...defaultAvailableSymbols],
    quoteCurrencies: [...defaultQuoteCurrencies]
  }

  const ok = (route, data) =>
    route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({
        code: 200,
        message: 'Success',
        data
      })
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

  const normalizeSymbol = (raw, preferredQuote) => {
    if (!raw) return null
    const value = String(raw)
      .trim()
      .toUpperCase()
      .replace('_', '-')
      .replace('/', '-')
      .replace(/\s+/g, '')
    if (value.includes('-')) return value
    const quoteCandidates = Array.from(
      new Set(
        [
          String(preferredQuote || '')
            .toUpperCase()
            .trim(),
          ...state.quoteCurrencies
        ].filter(Boolean)
      )
    ).sort((a, b) => b.length - a.length)
    for (const quote of quoteCandidates) {
      if (value.endsWith(quote) && value.length > quote.length) {
        return `${value.slice(0, -quote.length)}-${quote}`
      }
    }
    return null
  }

  const toMarketRow = (symbol, index) => ({
    symbol,
    lastPrice: 100 + index,
    price: 100 + index,
    change24h: index % 2 === 0 ? 1.2 : -0.8,
    volume24h: 10_000 + index * 100
  })

  const klineRows = () => {
    const now = Date.now()
    return Array.from({ length: 30 }).map((_, index) => {
      const ts = now - (30 - index) * 60_000
      const price = 100 + index * 0.5
      return {
        openTime: ts,
        open: price,
        high: price + 1,
        low: price - 1,
        close: price + 0.3,
        volume: 1000 + index * 10
      }
    })
  }

  await page.route('**/*', async (route) => {
    const req = route.request()
    const requestUrl = req.url()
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
    const method = req.method().toUpperCase()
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

    if (path.endsWith('/api/auth/refresh')) {
      return ok(route, refreshResponseData)
    }
    if (path.endsWith('/api/auth/me')) {
      return ok(route, {
        userId: 2001,
        tenantId: 1,
        username: 'e2e-user',
        displayName: 'E2E User',
        roles
      })
    }
    if (path.endsWith('/api/alerts/unread/count')) {
      return ok(route, 0)
    }
    const isUserSymbolsGet =
      method === 'GET' &&
      (path.endsWith('/api/user/symbols') || path.endsWith('/api/user/preferences/symbols'))
    const isUserSymbolsPut =
      method === 'PUT' &&
      (path.endsWith('/api/user/symbols') || path.endsWith('/api/user/preferences/symbols'))

    if (isUserSymbolsGet) {
      return ok(route, {
        selectedSymbols: state.selectedSymbols,
        availableSymbols: state.availableSymbols.map((symbol) => ({
          symbol,
          displayName: symbol,
          baseCurrency: symbol.split('-')[0],
          quoteCurrency: symbol.split('-')[1] || 'USDT'
        })),
        maxSelectable: 20
      })
    }
    if (path.endsWith('/api/user/preferences/symbols/quote-currencies') && method === 'GET') {
      const quoteStats = state.quoteCurrencies.map((quote) => ({
        quoteCurrency: quote,
        symbolCount: state.availableSymbols.filter((symbol) => symbol.endsWith(`-${quote}`)).length,
        exchangeCount: 3
      }))
      return ok(route, quoteStats)
    }
    if (path.endsWith('/api/user/preferences/symbols/custom') && method === 'POST') {
      const payload = req.postDataJSON() || {}
      const normalized = normalizeSymbol(payload.symbol, payload.quoteCurrency)
      if (!normalized) {
        return route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            code: 400,
            message: '交易对格式无效'
          })
        })
      }
      if (!state.availableSymbols.includes(normalized)) {
        state.availableSymbols.push(normalized)
      }
      if (!state.selectedSymbols.includes(normalized)) {
        state.selectedSymbols.push(normalized)
      }
      return ok(route, {
        addedSymbol: normalized,
        selectedSymbols: state.selectedSymbols,
        maxSelectable: 20
      })
    }
    if (isUserSymbolsPut) {
      const payload = req.postDataJSON() || {}
      const submitted = Array.isArray(payload.symbols) ? payload.symbols : []
      state.selectedSymbols = [...new Set(submitted.map((item) => String(item).toUpperCase()))]
      return ok(route, {
        selectedSymbols: state.selectedSymbols
      })
    }
    if (path.endsWith('/api/market/list')) {
      return ok(route, state.selectedSymbols.map(toMarketRow))
    }
    if (path.endsWith('/api/market/price')) {
      const symbol = url.searchParams.get('symbol') || 'BTC-USDT'
      return ok(route, {
        symbol,
        source: 'fused',
        price: 100.12,
        timestamp: Date.now()
      })
    }
    if (path.endsWith('/api/market/spread')) {
      const symbol = url.searchParams.get('symbol') || 'BTC-USDT'
      return ok(route, {
        stdSymbol: symbol,
        fusedPrice: 100.15,
        spread: 0.2,
        spreadPercent: 0.2,
        sourcePrices: {
          okx: 100.1,
          binance: 100.2
        },
        sourceWeights: {
          okx: 0.5,
          binance: 0.5
        },
        confidence: 0.95,
        timestamp: Date.now()
      })
    }
    if (path.endsWith('/api/market/kline')) {
      const data = klineRows()
      return ok(route, { data, count: data.length })
    }
    if (path.startsWith('/api/market/funding-rates/')) {
      return ok(route, {
        symbol: decodeURIComponent(path.split('/').at(-1)),
        latest: null,
        history: [],
        count: 0,
        provenance: 'NO_SAMPLE'
      })
    }
    if (path.endsWith('/trend') && path.startsWith('/api/monitor/')) {
      return ok(route, [])
    }
    if (path.endsWith('/api/symbol-config/page')) {
      return ok(route, {
        records: [],
        total: 0,
        pages: 0,
        current: 1,
        size: 20
      })
    }
    if (path.endsWith('/api/symbol-config/candidates')) {
      return ok(
        route,
        defaultAvailableSymbols.map((symbol) => ({
          symbol,
          exchangeCount: 3,
          exchanges: ['okx', 'binance', 'bybit']
        }))
      )
    }
    if (
      path.endsWith('/api/symbol-config/collectable') ||
      path.endsWith('/api/symbol-config/active')
    ) {
      return ok(
        route,
        defaultAvailableSymbols.map((symbol) => ({
          symbol,
          baseCurrency: symbol.split('-')[0],
          quoteCurrency: 'USDT',
          displayName: symbol
        }))
      )
    }

    return ok(route, {})
  })

  return state
}

const escapeRegExp = (value) => String(value).replace(/[.*+?^${}()|[\]\\]/g, '\\$&')

const symbolCheckbox = (dialog, symbol) =>
  dialog
    .locator('.el-checkbox')
    .filter({ hasText: new RegExp(`^\\s*${escapeRegExp(symbol)}\\s*$`) })
    .first()

const symbolCheckboxInput = (dialog, symbol) =>
  symbolCheckbox(dialog, symbol).locator('.el-checkbox__input')

test('non-admin user is redirected away from symbol management', async ({ page }) => {
  await bootstrapSession(page, ['ROLE_USER'])
  await setupApiMocks(page, ['ROLE_USER'])

  await page.goto('/symbol-management')
  await expect(page).toHaveURL(/\/dashboard$/)
})

test('symbol preference persists after save and reload', async ({ page }) => {
  await bootstrapSession(page, ['ROLE_ADMIN'])
  const state = await setupApiMocks(page, ['ROLE_ADMIN'])

  await page.goto('/market')
  await expect(page.getByText('实时行情')).toBeVisible()

  await page.getByRole('button', { name: '自选交易对' }).click()
  const preferenceDialog = page.locator('.el-dialog:has-text("自选交易对")').last()

  await symbolCheckbox(preferenceDialog, 'ETH-USDT').click()
  await expect(symbolCheckboxInput(preferenceDialog, 'ETH-USDT')).not.toHaveClass(/is-checked/)
  await symbolCheckbox(preferenceDialog, 'SOL-USDT').click()
  await expect(symbolCheckboxInput(preferenceDialog, 'SOL-USDT')).toHaveClass(/is-checked/)

  const saveRequest = page.waitForResponse(
    (response) =>
      response.url().includes('/api/user/symbols') && response.request().method() === 'PUT'
  )
  await preferenceDialog.getByRole('button', { name: '保存' }).click()
  await saveRequest

  expect(state.selectedSymbols).toEqual(['BTC-USDT', 'SOL-USDT'])

  await page.reload()
  await page.getByRole('button', { name: '自选交易对' }).click()
  const reloadedDialog = page.locator('.el-dialog:has-text("自选交易对")').last()

  await expect(symbolCheckboxInput(reloadedDialog, 'BTC-USDT')).toHaveClass(/is-checked/)
  await expect(symbolCheckboxInput(reloadedDialog, 'SOL-USDT')).toHaveClass(/is-checked/)
  await expect(symbolCheckboxInput(reloadedDialog, 'ETH-USDT')).not.toHaveClass(/is-checked/)
})

test('custom symbol can be validated and added from preference dialog', async ({ page }) => {
  await bootstrapSession(page, ['ROLE_ADMIN'])
  const state = await setupApiMocks(page, ['ROLE_ADMIN'], ['BTC-USDT'])

  await page.goto('/market')
  await page.getByRole('button', { name: '自选交易对' }).click()
  const preferenceDialog = page.locator('.el-dialog:has-text("自选交易对")').last()

  await preferenceDialog.getByPlaceholder('输入 BTCUSDT / BTCUSDC / ETHBTC').fill('DOGEUSDT')
  const addRequest = page.waitForResponse(
    (response) =>
      response.url().includes('/api/user/preferences/symbols/custom') &&
      response.request().method() === 'POST'
  )
  await preferenceDialog.getByRole('button', { name: '自动校验并添加' }).click()
  await addRequest

  expect(state.selectedSymbols).toContain('DOGE-USDT')
  await expect(symbolCheckbox(preferenceDialog, 'DOGE-USDT')).toBeVisible()
  await expect(symbolCheckboxInput(preferenceDialog, 'DOGE-USDT')).toHaveClass(/is-checked/)
})

test('custom btc-quote symbol can be validated and added from preference dialog', async ({
  page
}) => {
  await bootstrapSession(page, ['ROLE_ADMIN'])
  const state = await setupApiMocks(page, ['ROLE_ADMIN'], ['BTC-USDT'])

  await page.goto('/market')
  await page.getByRole('button', { name: '自选交易对' }).click()
  const preferenceDialog = page.locator('.el-dialog:has-text("自选交易对")').last()

  await preferenceDialog.getByPlaceholder('输入 BTCUSDT / BTCUSDC / ETHBTC').fill('ETHBTC')
  const addRequest = page.waitForResponse(
    (response) =>
      response.url().includes('/api/user/preferences/symbols/custom') &&
      response.request().method() === 'POST'
  )
  await preferenceDialog.getByRole('button', { name: '自动校验并添加' }).click()
  await addRequest

  expect(state.selectedSymbols).toContain('ETH-BTC')
  await expect(symbolCheckbox(preferenceDialog, 'ETH-BTC')).toBeVisible()
  await expect(symbolCheckboxInput(preferenceDialog, 'ETH-BTC')).toHaveClass(/is-checked/)
})

test('mobile navigation opens as an accessible drawer and closes after routing', async ({
  page
}, testInfo) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await bootstrapSession(page, ['ROLE_USER'])
  await setupApiMocks(page, ['ROLE_USER'])

  await page.goto('/market')
  await expect(page.getByText('实时行情')).toBeVisible()

  const aside = page.locator('.layout-aside')
  const openNavigation = page.getByRole('button', { name: '打开侧边导航' })
  await expect(openNavigation).toHaveAttribute('aria-expanded', 'false')
  await expect(aside).toHaveAttribute('aria-hidden', 'true')

  await openNavigation.click()
  await expect(page.locator('.collapse-btn[aria-label="关闭侧边导航"]')).toHaveAttribute(
    'aria-expanded',
    'true'
  )
  await expect(aside).toHaveClass(/is-mobile-open/)
  await expect(aside).toHaveAttribute('aria-hidden', 'false')
  await expect(page.locator('.main-container')).toHaveAttribute('aria-hidden', 'true')
  await expect(page.getByRole('button', { name: '关闭侧边导航' })).toHaveCount(1)
  await expect(page.getByRole('button', { name: '关闭侧边导航' })).toBeFocused()
  await expect.poll(async () => Math.round((await aside.boundingBox())?.x ?? -999)).toBe(0)
  await page.screenshot({ path: testInfo.outputPath('mobile-navigation.png'), fullPage: true })

  await page.keyboard.press('Escape')
  await expect(aside).not.toHaveClass(/is-mobile-open/)
  await expect(openNavigation).toBeFocused()

  await openNavigation.click()
  await page.getByText('运行总览', { exact: true }).click()
  await expect(page).toHaveURL(/\/dashboard$/)
  await expect(aside).not.toHaveClass(/is-mobile-open/)
  await expect(page.getByRole('button', { name: '打开侧边导航' })).toHaveAttribute(
    'aria-expanded',
    'false'
  )
})
