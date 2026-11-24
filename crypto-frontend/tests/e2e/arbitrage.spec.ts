import { AxeBuilder } from '@axe-core/playwright'
import { expect, type Page } from '@playwright/test'

import { publish, serveBroker } from './broker'
import { test } from './fixtures'
import { fulfillWith, serveArbitrage, serveWorkspaceShell } from './samples'

const axe = (page: Page) => new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()

/** The workspace, the opportunities and a broker that records the arbitrage subscriptions. */
async function serveArbitragePage(page: Page, name?: Parameters<typeof serveArbitrage>[1]) {
  await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
  await serveWorkspaceShell(page)
  const calls = await serveArbitrage(page, name)
  const broker = await serveBroker(page, (destination) => destination.endsWith('/arbitrage'))
  return { ...calls, broker }
}

test.describe('arbitrage', () => {
  test('reads the net spread of each opportunity and puts a pushed one on top', async ({ page }) => {
    const { reads, broker } = await serveArbitragePage(page)
    await page.goto('/arbitrage?hours=72')
    const table = page.getByRole('table', { name: '套利机会' })
    await expect(table.getByRole('row')).toHaveCount(5)
    expect(reads[0]?.get('recentHours')).toBe('72')
    await expect(table.getByText('毛价差 0.60% 减估算往返成本 0.25%，净价差 0.35%')).toBeAttached()

    await expect.poll(() => broker.subscriptions.has('/topic/tenant/1/arbitrage')).toBe(true)
    const before = reads.length
    publish(
      broker,
      '/topic/tenant/1/arbitrage',
      {
        tenantId: 1,
        symbol: 'XRP-USDT',
        detectedAt: Date.parse('2026-10-23T10:05:00Z'),
        highExchange: 'binance',
        highPrice: 0.5521,
        lowExchange: 'okx',
        lowPrice: 0.5487,
        // A main-pipeline push without a spread: since FR-38 the backend leaves it out rather than sending 0.
        sourceType: 'mainline_alert',
        sourceLabel: '主链实时套利预警',
      },
      'push-1',
    )
    await expect(table.getByRole('row')).toHaveCount(6)
    await expect(table.getByRole('row').nth(1)).toContainText('XRP-USDT')
    await expect(table.getByRole('row').nth(1)).toContainText('推送未带价差，以读取为准')
    await expect.poll(() => reads.length).toBeGreaterThan(before)
    await expect(page.getByText('实时推送已连接，每 60 秒核对一次汇总')).toBeVisible()
  })

  for (const theme of ['dark', 'light'] as const) {
    test(`meets WCAG 2.1 AA with opportunities and a narrowed route in the ${theme} theme`, async ({ page }) => {
      await serveArbitragePage(page)
      await page.goto('/arbitrage?buy=okx&sell=binance')
      await page.evaluate((value) => document.documentElement.setAttribute('data-theme', value), theme)
      await expect(page.getByRole('table', { name: '套利机会' }).getByRole('row')).toHaveCount(2)
      expect((await axe(page)).violations).toEqual([])
    })
  }

  test('says plainly when neither source has produced anything', async ({ page }) => {
    await serveArbitragePage(page, 'arbitrage/opportunities.empty')
    await page.goto('/arbitrage')
    await expect(page.getByText('两个来源最近都没有产生机会（独立套利作业未开启）。')).toBeVisible()
    expect((await axe(page)).violations).toEqual([])
  })

  test('fits a phone without scrolling sideways, as cards', async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    await serveArbitragePage(page)
    await page.goto('/arbitrage')
    await expect(page.getByRole('list', { name: '套利机会' }).locator(':scope > li')).toHaveCount(4)
    expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
    expect((await axe(page)).violations).toEqual([])
  })
})
