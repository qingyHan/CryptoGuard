import { expect, test } from '@playwright/test'
import { installBackendFreeBrowserMocks } from './support/backend-free-browser.js'
import { expectNoAccessibilityViolations } from './support/accessibility.js'

const ok = (route, data) =>
  route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: 200, message: 'Success', data })
  })

const setupAuthenticatedPage = async (page, theme) => {
  await page.addInitScript(
    ({ activeTheme }) => {
      localStorage.setItem('refresh_token', 'a11y-refresh-token')
      localStorage.setItem('crypto-guard-theme', activeTheme)
      localStorage.setItem(
        'user_profile',
        JSON.stringify({ userId: 4200, username: 'a11y-user', roles: ['ROLE_ADMIN'] })
      )
    },
    { activeTheme: theme }
  )

  await page.route('**/*', async (route) => {
    const path = new URL(route.request().url()).pathname
    if (!path.startsWith('/api/')) {
      await route.continue()
      return
    }
    if (path.endsWith('/api/auth/me')) {
      return ok(route, { userId: 4200, username: 'a11y-user', roles: ['ROLE_ADMIN'] })
    }
    if (path.endsWith('/api/auth/refresh')) {
      return ok(route, {
        accessToken: 'a11y-access-token',
        refreshToken: 'a11y-refresh-token',
        user: { userId: 4200, username: 'a11y-user', roles: ['ROLE_ADMIN'] }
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
    if (path.endsWith('/api/lineage/nodes')) {
      return ok(route, [
        { name: 'Binance', category: 'source', layer: 0, status: 'RUNNING' },
        { name: 'ODS Trades', category: 'ods', layer: 1, status: 'RUNNING' },
        { name: 'API Service', category: 'api', layer: 2, status: 'DEGRADED' }
      ])
    }
    if (path.endsWith('/api/lineage/links')) {
      return ok(route, [
        { source: 'Binance', target: 'ODS Trades', status: 'RUNNING' },
        { source: 'ODS Trades', target: 'API Service', status: 'DEGRADED' }
      ])
    }
    return ok(route, [])
  })
  await installBackendFreeBrowserMocks(page)
}

for (const theme of ['light', 'dark']) {
  test(`data lineage passes the WCAG A/AA automated audit in ${theme} theme`, async ({ page }) => {
    await setupAuthenticatedPage(page, theme)
    await page.goto('/data-lineage')
    await expect(page).toHaveURL(/\/data-lineage$/)
    await expect(page.getByRole('heading', { name: '数据血缘' })).toBeVisible()
    await expect(page.locator('.lineage-chart canvas')).toBeVisible()
    await expectNoAccessibilityViolations(page, expect)
  })
}

for (const entry of [
  { path: '/login', heading: '登录' },
  { path: '/register', heading: '创建新账户' }
]) {
  test(`${entry.path} passes the WCAG A/AA automated audit`, async ({ page }) => {
    await page.goto(entry.path)
    await expect(page.getByRole('heading', { name: entry.heading })).toBeVisible()
    await expectNoAccessibilityViolations(page, expect)
  })
}
