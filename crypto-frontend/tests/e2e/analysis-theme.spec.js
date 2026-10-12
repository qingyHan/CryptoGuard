/**
 * 深度分析页主题契约。
 *
 * 只使用浏览器内 mock 数据验证页面结构和计算样式，不依赖真实后端或行情链路。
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

test('analysis dark theme keeps nested analytical panels on semantic surfaces', async ({
  page
}, testInfo) => {
  const pageErrors = []
  page.on('pageerror', (error) => pageErrors.push(error.message))

  await page.addInitScript(() => {
    localStorage.setItem('access_token', 'e2e-access-token')
    localStorage.setItem('token', 'e2e-access-token')
    localStorage.setItem('crypto-guard-theme', 'dark')
    localStorage.setItem(
      'user_profile',
      JSON.stringify({ userId: 4002, username: 'analysis-e2e', roles: ['ROLE_USER'] })
    )
  })

  await page.route('**/*', async (route) => {
    const path = new URL(route.request().url()).pathname
    if (!path.startsWith('/api/')) {
      await route.continue()
      return
    }
    if (path.endsWith('/api/auth/me')) {
      return ok(route, { userId: 4002, username: 'analysis-e2e', roles: ['ROLE_USER'] })
    }
    if (path.endsWith('/api/alerts/unread/count')) return ok(route, 0)
    if (path.endsWith('/api/auth/refresh')) {
      return ok(route, {
        accessToken: 'e2e-access-token',
        user: { userId: 4002, username: 'analysis-e2e', roles: ['ROLE_USER'] }
      })
    }
    if (path.endsWith('/api/user/symbols') || path.endsWith('/api/user/preferences/symbols')) {
      return ok(route, {
        selectedSymbols: ['BTC-USDT', 'ETH-USDT'],
        availableSymbols: [
          { symbol: 'BTC-USDT', displayName: 'BTC/USDT' },
          { symbol: 'ETH-USDT', displayName: 'ETH/USDT' }
        ],
        maxSelectable: 20
      })
    }
    if (
      path.endsWith('/api/analysis/model/signals') ||
      path.endsWith('/api/analysis/model/drift') ||
      path.endsWith('/api/analysis/model/outcomes')
    ) {
      return ok(route, { items: [] })
    }
    return ok(route, {})
  })
  await installBackendFreeBrowserMocks(page)

  await page.goto('/analysis')
  await expect(page).toHaveURL(/\/analysis$/)
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  await page.waitForTimeout(1_000)
  expect(pageErrors).toEqual([])
  await expect(page.getByRole('heading', { name: '深度分析' })).toBeVisible()
  await expect(page.locator('.pipeline-item').first()).toBeVisible({ timeout: 10_000 })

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
      pipeline: backgroundOf('.pipeline-item'),
      report: backgroundOf('.report-item'),
      indicator: backgroundOf('.macd-item'),
      expectedHover: resolveToken('--color-bg-hover')
    }
  })

  expect(surfaces.pipeline).toBe(surfaces.expectedHover)
  expect(surfaces.report).toBe(surfaces.expectedHover)
  expect(surfaces.indicator).toBe(surfaces.expectedHover)
  await expectNoAccessibilityViolations(page, expect)
  await expectStableScreenshot(page, expect, 'analysis-dark.png')
  await page.screenshot({ path: testInfo.outputPath('analysis-dark.png'), fullPage: true })
})
