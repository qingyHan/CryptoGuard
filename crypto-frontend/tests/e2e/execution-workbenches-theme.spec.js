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
    localStorage.setItem('refresh_token', 'e2e-refresh-token')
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
        refreshToken: 'e2e-refresh-token',
        user: { userId: 4004, username: 'execution-e2e', roles: ['ROLE_USER'] }
      })
    }
    if (path.endsWith('/api/alerts/unread/count')) return ok(route, { count: 0 })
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

test('execution workbenches share semantic dark surfaces', async ({ page }) => {
  const pageErrors = []
  page.on('pageerror', (error) => pageErrors.push(error.message))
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
