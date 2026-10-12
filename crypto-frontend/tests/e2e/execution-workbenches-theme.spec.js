/**
 * 执行与策略工作台暗色主题契约。
 *
 * 仅使用浏览器内 mock，覆盖套利、策略、回测和模拟盘，不启动真实行情、撮合或回测任务。
 */
import { expect, test } from '@playwright/test'
import { installBackendFreeBrowserMocks } from './support/backend-free-browser.js'
import { expectNoAccessibilityViolations } from './support/accessibility.js'
import { expectStableScreenshot } from './support/visual-regression.js'

const ok = (route, data) =>
  route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: 200, message: 'Success', data })
  })

const setupSessionAndMocks = async (page) => {
  await page.addInitScript(() => {
    localStorage.setItem('crypto-guard-theme', 'dark')
    localStorage.setItem(
      'user_profile',
      JSON.stringify({ userId: 4004, username: 'execution-e2e', roles: ['ROLE_USER'] })
    )
  })

  await page.route('**/*', async (route) => {
    const url = new URL(route.request().url())
    const path = url.pathname
    if (!path.startsWith('/api/')) {
      await route.continue()
      return
    }
    if (path.endsWith('/api/auth/me')) {
      return ok(route, { userId: 4004, username: 'execution-e2e', roles: ['ROLE_USER'] })
    }
    if (path.endsWith('/api/auth/refresh')) {
      return ok(route, {
        accessToken: 'e2e-access-token',
        user: { userId: 4004, username: 'execution-e2e', roles: ['ROLE_USER'] }
      })
    }
    if (path.endsWith('/api/alerts/unread/count')) return ok(route, 0)
    if (path.endsWith('/api/monitor/dq/suspect')) {
      return ok(route, { summary: {}, bySource: [], items: [] })
    }
    if (path.endsWith('/api/user/symbols') || path.endsWith('/api/user/preferences/symbols')) {
      return ok(route, {
        selectedSymbols: ['BTC-USDT'],
        availableSymbols: [{ symbol: 'BTC-USDT', displayName: 'BTC/USDT' }],
        maxSelectable: 20
      })
    }
    if (path.endsWith('/api/arbitrage/opportunities')) {
      return ok(route, {
        summary: {
          total_alerts: 2,
          avg_spread_pct: 0.36,
          max_spread_pct: 0.82,
          active_symbols: 1,
          latest_detected_at: Date.now()
        },
        sourceBreakdown: {
          independentJobCount: 1,
          mainlineAlertCount: 1,
          independentJobEnabled: true,
          mainlineAlertEnabled: true
        },
        topSymbols: [{ symbol: 'BTC-USDT', alert_count: 2, max_spread_pct: 0.82 }],
        topRoutes: [
          {
            route: 'OKX -> Binance',
            low_exchange: 'OKX',
            high_exchange: 'Binance',
            avg_spread_pct: 0.36,
            max_spread_pct: 0.82
          }
        ],
        items: []
      })
    }
    if (path.endsWith('/api/strategies')) {
      return ok(route, [
        {
          id: 1,
          strategyName: 'BTC 价格异动',
          strategyType: 'PRICE_SPIKE',
          symbols: 'BTC-USDT',
          parameters: { threshold: 3, timeWindow: 30 },
          enabled: true
        }
      ])
    }
    if (path.endsWith('/api/backtests/strategies')) {
      return ok(route, ['MACD', 'RSI', 'BOLLINGER', 'KDJ'])
    }
    if (path.endsWith('/api/analysis/backtest/runs/recent')) return ok(route, [])
    return ok(route, {})
  })
  await installBackendFreeBrowserMocks(page)
}

for (const endpoint of ['/api/analysis/dq/quarantine', '/api/monitor/dq/autonomy']) {
  for (const kind of ['business', 'http']) {
    test(`DQ clears the workspace and recovers after ${endpoint} ${kind} denial`, async ({
      page
    }) => {
      await setupSessionAndMocks(page)
      await page.route('**/api/analysis/dq/quarantine?*', (route) =>
        ok(route, {
          summary: { quarantined_last_24h: 1 },
          items: [{ std_symbol: 'BTC-USDT', reason_code: 'LOW_DQ_SCORE', dq_score: 0 }]
        })
      )
      const errors = []
      page.on('pageerror', (error) => errors.push(error.message))
      await page.goto('/dq-quarantine')
      await page.addStyleTag({ content: '.el-message { transition: none !important; }' })
      const shell = page.locator('.page-shell')
      await expect(shell).toHaveAttribute('data-state', 'success')
      await expect(page.locator('.stats-bar')).toBeVisible()
      const takeover = page.getByRole('button', { name: '人工接管', exact: true })
      await expect(takeover).toBeVisible()
      const matches = (url) => url.pathname === endpoint
      await page.route(matches, (route) =>
        route.fulfill({
          status: kind === 'http' ? 403 : 200,
          contentType: 'application/json',
          body: JSON.stringify({ code: 403, message: 'Forbidden' })
        })
      )
      await page.getByRole('button', { name: '刷新', exact: true }).click()
      await expect(shell).toHaveAttribute('data-state', 'permission-denied')
      await expect(page.getByText('无权访问此数据')).toBeVisible()
      await expect(page.locator('.stats-bar, .el-table, .filter-form')).toHaveCount(0)
      await expect(takeover).toHaveCount(0)
      await expectNoAccessibilityViolations(page, expect)
      await page.unroute(matches)
      await page.getByRole('button', { name: '重新检查权限', exact: true }).click()
      await expect(shell).toHaveAttribute('data-state', 'success')
      await expect(page.locator('.stats-bar')).toBeVisible()
      await expect(takeover).toBeVisible()
      await expect(page.getByText('无权访问此数据')).toHaveCount(0)
      expect(errors).toEqual([])
    })
  }
}

test('DQ empty snapshots become stale on refresh failure and recover independently', async ({
  page
}) => {
  await setupSessionAndMocks(page)
  await page.goto('/dq-quarantine')
  await page.addStyleTag({ content: '.el-message { transition: none !important; }' })
  await expect(page.locator('.page-shell')).toHaveAttribute('data-state', 'empty')
  const suspectPath = '**/api/monitor/dq/suspect?*'
  const mainPath = '**/api/analysis/dq/quarantine?*'
  const fail = (route) =>
    route.fulfill({
      status: 503,
      contentType: 'application/json',
      body: JSON.stringify({ code: 503, message: 'offline' })
    })
  await page.route(mainPath, fail)
  await page.route(suspectPath, fail)
  await page.getByRole('button', { name: '刷新', exact: true }).click()
  await expect(page.locator('.page-shell')).toHaveAttribute('data-state', 'stale')
  await expect(page.getByText(/实时事件不代表汇总已更新/)).toBeVisible()
  await expect(page.getByText(/可疑数据刷新失败，保留上次快照/)).toBeVisible()
  await expectNoAccessibilityViolations(page, expect)
  await page.unroute(mainPath, fail)
  await page.getByRole('button', { name: '刷新', exact: true }).click()
  await expect(page.locator('.page-shell')).toHaveAttribute('data-state', 'empty')
  await expect(page.getByText(/可疑数据刷新失败，保留上次快照/)).toBeVisible()
  await page.unroute(suspectPath, fail)
  await page.getByRole('button', { name: '刷新', exact: true }).click()
  await expect(page.getByText(/可疑数据刷新失败，保留上次快照/)).toHaveCount(0)
})

for (const denial of ['business', 'http']) {
  test(`DQ suspect ${denial} denial is isolated and recoverable`, async ({ page }) => {
    await setupSessionAndMocks(page)
    let denied = false
    await page.route('**/api/monitor/dq/suspect?*', (route) =>
      denied
        ? route.fulfill({
            status: denial === 'http' ? 403 : 200,
            contentType: 'application/json',
            body: JSON.stringify({ code: 403, message: 'Forbidden' })
          })
        : ok(route, {
            summary: { total_events: 1 },
            bySource: [],
            items: [{ symbol: 'BTC-USDT', source: 'Bybit', deviation_sigma: 4 }]
          })
    )
    await page.goto('/dq-quarantine')
    await page.addStyleTag({ content: '.el-message { transition: none !important; }' })
    const suspect = page.locator('.suspect-table')
    await expect(suspect.getByText('Bybit')).toBeVisible()
    const takeover = page.getByRole('button', { name: '人工接管', exact: true })
    await expect(takeover).toBeVisible()
    denied = true
    await page.getByRole('button', { name: '刷新', exact: true }).click()
    await expect(page.getByText('无权读取跨源可疑数据')).toBeVisible()
    await expect(page.getByText('无权访问此数据')).toBeVisible()
    await expect(suspect).toHaveCount(0)
    await expect(page.locator('.page-shell')).toHaveAttribute('data-state', 'empty')
    await expect(takeover).toBeVisible()
    await expectNoAccessibilityViolations(page, expect)
    denied = false
    await page.getByRole('button', { name: '重新检查可疑数据权限', exact: true }).click()
    await expect(suspect.getByText('Bybit')).toBeVisible()
    await expect(page.getByText('无权读取跨源可疑数据')).toHaveCount(0)
  })

  test(`arbitrage isolates drafts, retains stale snapshots and recovers from ${denial} denial`, async ({
    page
  }) => {
    await setupSessionAndMocks(page)
    let mode = 'success'
    const queries = []
    const errors = []
    page.on('pageerror', (error) => errors.push(error.message))
    await page.route('**/api/arbitrage/opportunities?*', async (route) => {
      const url = new URL(route.request().url())
      queries.push(Object.fromEntries(url.searchParams))
      if (mode !== 'success')
        return route.fulfill({
          status: mode === 'offline' ? 503 : denial === 'http' ? 403 : 200,
          contentType: 'application/json',
          body: JSON.stringify({ code: mode === 'offline' ? 503 : 403, message: mode })
        })
      return ok(route, {
        summary: { total_alerts: 24, avg_spread_pct: 1, max_spread_pct: 1, active_symbols: 1 },
        topSymbols: [],
        topRoutes: [],
        sourceBreakdown: { independentJobEnabled: true, independentJobCount: 1 },
        items: [
          {
            symbol: 'BTC-USDT',
            source_label: '独立套利作业',
            route: 'OKX -> Bybit',
            spread_pct: 1,
            net_spread_pct: 0.8,
            high_exchange: 'Bybit',
            low_exchange: 'OKX',
            high_price: 101,
            low_price: 100,
            detected_at: 1789000000000,
            duration_ms: 1000,
            exchange_count: 2,
            confidence: 0.9
          }
        ]
      })
    })
    await page.goto('/arbitrage')
    // Audit toast text at full opacity, not a transient frame of its fade animation.
    // Keep the toast itself in the accessibility tree and contrast audit.
    await page.addStyleTag({ content: '.el-message { transition: none !important; }' })
    const shell = page.locator('.page-shell')
    await expect(shell).toHaveAttribute('data-state', 'success')
    await expect(page.locator('.el-table').getByText('BTC-USDT')).toBeVisible()
    await page.getByRole('combobox', { name: '时间窗口', exact: true }).press('Enter')
    await page.getByRole('option', { name: '72 小时', exact: true }).click()
    await expect(page.getByText('24h 窗口内', { exact: true })).toBeVisible()
    await page.getByRole('button', { name: '刷新', exact: true }).click()
    await expect(shell).toHaveAttribute('data-state', 'success')
    expect(queries.at(-1).recentHours).toBe('24')
    await page.getByRole('button', { name: '查询', exact: true }).click()
    await expect(page.getByText('72h 窗口内', { exact: true })).toBeVisible()
    await expect(shell).toHaveAttribute('data-state', 'success')
    expect(queries.at(-1).recentHours).toBe('72')
    mode = 'offline'
    await page.getByRole('button', { name: '刷新', exact: true }).click()
    await expect(shell).toHaveAttribute('data-state', 'stale')
    await expect(page.getByText(/刷新失败，保留上次快照/)).toBeVisible()
    await expect(page.locator('.el-table').getByText('BTC-USDT')).toBeVisible()
    const tableScroll = page.locator('.el-table__body-wrapper .el-scrollbar__wrap')
    await expect(tableScroll).toHaveAttribute('tabindex', '0')
    await tableScroll.focus()
    await expect(tableScroll).toBeFocused()
    await tableScroll.press('ArrowRight')
    await expect.poll(() => tableScroll.evaluate((node) => node.scrollLeft)).toBeGreaterThan(0)
    await expectNoAccessibilityViolations(page, expect)
    mode = 'denied'
    await page.getByRole('button', { name: '重新加载', exact: true }).click()
    await expect(shell).toHaveAttribute('data-state', 'permission-denied')
    await expect(page.getByText('无权访问此数据')).toBeVisible()
    await expect(page.locator('.stats-bar, .table-card, .top-panels')).toHaveCount(0)
    await expectNoAccessibilityViolations(page, expect)
    mode = 'success'
    await page.getByRole('button', { name: '重新检查权限', exact: true }).click()
    await expect(shell).toHaveAttribute('data-state', 'success')
    await expect(page.locator('.el-table').getByText('BTC-USDT')).toBeVisible()
    await expect(page.getByText('无权访问此数据')).toHaveCount(0)
    expect(queries.at(-1).recentHours).toBe('72')
    expect(errors).toEqual([])
  })
}

test('strategy read denial hides restricted rows and recovers after a successful refresh', async ({
  page
}) => {
  await setupSessionAndMocks(page)
  await page.goto('/strategies')
  await expect(page.getByText('BTC 价格异动')).toBeVisible()
  await page.route('**/api/strategies', async (route) => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ code: 403, message: 'Forbidden' })
    })
  })
  await page.getByRole('button', { name: '刷新', exact: true }).click()
  await expect(page.getByText('无权访问此数据')).toBeVisible()
  await expect(page.getByText('BTC 价格异动')).toHaveCount(0)
  await expect(page.getByRole('button', { name: '创建策略', exact: true })).toBeDisabled()
  await expect(page.locator('.el-table')).toHaveCount(0)
  await page.unroute('**/api/strategies')
  await page.getByRole('button', { name: '刷新', exact: true }).click()
  await expect(page.getByText('BTC 价格异动')).toBeVisible()
  await expect(page.getByRole('button', { name: '创建策略', exact: true })).toBeEnabled()
  await expect(page.getByText('无权访问此数据')).toHaveCount(0)
})

test('execution workbenches share semantic dark surfaces', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', (error) => pageErrors.push(error.message))
  page.on('console', (message) => {
    if (/(响应.*(?:无效|格式)|契约.*错误)/.test(message.text())) pageErrors.push(message.text())
  })
  await setupSessionAndMocks(page)

  await page.goto('/arbitrage')
  await expect(page.getByRole('heading', { name: '套利监控' })).toBeVisible()
  await expect(page.locator('.route-chip')).toBeVisible()
  const arbitrageSurface = await page.evaluate(() => {
    const probe = document.createElement('span')
    probe.style.backgroundColor = 'var(--color-bg-card)'
    document.body.appendChild(probe)
    const expected = getComputedStyle(probe).backgroundColor
    probe.remove()
    return {
      actual: getComputedStyle(document.querySelector('.route-chip')).backgroundColor,
      expected
    }
  })
  expect(arbitrageSurface.actual).toBe(arbitrageSurface.expected)
  await expect(page.getByText('独立作业 1')).toBeVisible()
  await expectNoAccessibilityViolations(page, expect)
  await expectStableScreenshot(page, expect, 'arbitrage-dark.png')

  await page.goto('/strategies')
  await expect(page.getByRole('heading', { name: '策略配置' })).toBeVisible()
  await expect(page.getByText('BTC 价格异动')).toBeVisible()
  await expectNoAccessibilityViolations(page, expect)
  await expectStableScreenshot(page, expect, 'strategies-dark.png')

  await page.goto('/backtest')
  await expect(page.getByRole('heading', { name: '策略回测' })).toBeVisible()
  await expect(page.getByText('回测参数配置')).toBeVisible()
  await expectNoAccessibilityViolations(page, expect)
  await expectStableScreenshot(page, expect, 'backtest-dark.png')

  await page.goto('/paper-trading')
  await expect(page.getByRole('heading', { name: '模拟盘' })).toBeVisible()
  await expect(page.locator('.feed-status-item').first()).toBeVisible()
  const paperSurface = await page.evaluate(() => {
    const probe = document.createElement('span')
    probe.style.backgroundColor = 'var(--color-bg-elevated)'
    document.body.appendChild(probe)
    const expected = getComputedStyle(probe).backgroundColor
    probe.remove()
    return {
      actual: getComputedStyle(document.querySelector('.feed-status-item')).backgroundColor,
      expected
    }
  })
  expect(paperSurface.actual).toBe(paperSurface.expected)
  await expectNoAccessibilityViolations(page, expect)
  await expectStableScreenshot(page, expect, 'paper-trading-dark.png')

  await page.goto('/dq-quarantine')
  await expect(page.getByRole('heading', { name: '质量隔离台' })).toBeVisible()
  await expect(page.getByRole('heading', { name: '链路与处置闭环' })).toBeVisible()
  await expect(page.getByRole('heading', { name: '24 小时质量态势' })).toBeVisible()
  await expectNoAccessibilityViolations(page, expect)
  await expectStableScreenshot(page, expect, 'dq-quarantine-dark.png')
  expect(pageErrors).toEqual([])
})
