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

  test('fits a phone without scrolling sideways: the interval choice scrolls within itself', async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
    await serveWorkspaceShell(page)
    await serveMarket(page)
    await page.goto('/market')
    await expect(page.getByRole('heading', { name: '行情中心', level: 1 })).toBeVisible()
    await expect(page.getByRole('group', { name: 'K 线周期' })).toBeVisible()
    expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
    expect(
      (await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()).violations,
    ).toEqual([])
  })

  test('opens at a moment someone pointed to, then goes back to the live chart [B-M7-08]', async ({ page }) => {
    await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
    await serveWorkspaceShell(page)
    await serveMarket(page)
    const at = Date.parse('2026-10-18T02:03:20Z')
    await page.goto(`/market?symbol=BTC-USDT&interval=1m&at=${String(at)}&alertId=A-1`)

    const chart = page.getByRole('region', { name: 'K 线' })
    await expect(chart.getByRole('status')).toHaveText(/^历史窗口 · 已定位/)
    await expect(chart.getByRole('switch', { name: /^信号/ })).toBeDisabled()

    await chart.getByRole('button', { name: '返回最新行情' }).click()
    await expect(page).toHaveURL(/\/market\?symbol=BTC-USDT&interval=1m$/)
    await expect(chart.getByRole('status')).toHaveCount(0)
    await expect(chart.getByRole('switch', { name: '信号 (2)' })).toBeChecked()
  })

  test('edits the watchlist in a dialog that meets WCAG 2.1 AA, saving the new order [B-M7-16]', async ({ page }) => {
    await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
    await serveWorkspaceShell(page)
    const calls = await serveMarket(page)
    await page.goto('/market')

    await page.getByRole('navigation', { name: /^自选/ }).getByRole('button', { name: '管理自选' }).click()
    const dialog = page.getByRole('dialog', { name: '管理自选' })
    await expect(dialog.getByRole('radio', { name: 'USDC' })).toBeVisible()
    const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()
    expect(results.violations).toEqual([])

    await dialog.getByRole('button', { name: '上移 ETH/USDT' }).click()
    await dialog.getByRole('button', { name: '保存' }).click()
    await expect(dialog).toBeHidden()
    expect(calls.saves).toEqual([{ symbols: ['ETH-USDT', 'BTC-USDT', 'BNB-USDT', 'SOL-USDT'] }])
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
      await expect(page.getByRole('figure', { name: 'BTC 资金费率与基差率走势' })).toBeVisible()
      const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()
      expect(results.violations).toEqual([])
    })
  }
})
