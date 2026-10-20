import { AxeBuilder } from '@axe-core/playwright'
import { expect } from '@playwright/test'

import { test } from './fixtures'
import { fulfillWith, serveMarket, serveWorkspaceShell } from './samples'

test.describe('market', () => {
  test('opens directly, follows the chosen pair and keeps polling without a realtime link [B-M7-18]', async ({
    page,
  }) => {
    await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
    await serveWorkspaceShell(page)
    const calls = await serveMarket(page)
    await page.goto('/market')

    await expect(page.getByRole('heading', { name: '行情中心', level: 1 })).toBeVisible()
    const list = page.getByRole('navigation', { name: /^自选/ })
    await expect(list.getByRole('button', { name: /BTC/ })).toHaveAttribute('aria-current', 'true')
    await expect(list.getByText('67,412.50 USDT')).toBeVisible()

    await list.getByRole('button', { name: /ETH/ }).click()
    await expect(page).toHaveURL(/\/market\?symbol=ETH-USDT$/)
    await expect(page.getByRole('region', { name: /ETH/ }).getByText('3,486.72', { exact: true })).toBeVisible()
    await expect(page.getByRole('table', { name: 'ETH 各来源对比' })).toBeVisible()

    const before = calls.lists
    await expect.poll(() => calls.lists, { timeout: 12_000 }).toBeGreaterThan(before)
  })

  for (const theme of ['dark', 'light'] as const) {
    test(`meets WCAG 2.1 AA in the ${theme} theme`, async ({ page }) => {
      await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
      await serveWorkspaceShell(page)
      await serveMarket(page)
      await page.goto('/market')
      await page.evaluate((value) => document.documentElement.setAttribute('data-theme', value), theme)

      await expect(page.getByRole('table', { name: 'BTC 各来源对比' })).toBeVisible()
      await expect(page.getByRole('figure', { name: /K 线/ })).toBeVisible()
      const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()
      expect(results.violations).toEqual([])
    })
  }
})
