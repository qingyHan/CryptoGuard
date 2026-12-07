import { AxeBuilder } from '@axe-core/playwright'
import { expect, type Page } from '@playwright/test'

import { analysisCapture, envelopeOf, riskWithUnknownPosition } from '../support/fixtures/analysis.ts'
import { test } from './fixtures'
import { gotoWithTheme } from './theme'
import { fulfillWith, serveWorkspaceShell } from './samples'

const axe = (page: Page) => new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()

const json = (data: unknown): { contentType: string; body: string } => ({
  contentType: 'application/json',
  body: JSON.stringify(envelopeOf(data)),
})

/** Serves the workspace and analysis of BTC-USDT; collects uncaught page errors. */
async function serveAnalysis(page: Page, empty = false): Promise<{ errors: Error[] }> {
  const errors: Error[] = []
  page.on('pageerror', (error) => {
    errors.push(error)
  })
  await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
  await serveWorkspaceShell(page)
  await page.route('**/api/user/symbols', (route) => fulfillWith(route, 'user/symbols.ok'))
  await page.route('**/api/monitor/dq/incident', (route) => fulfillWith(route, 'monitor/incident.pass'))
  await page.route('**/api/monitor/dq', (route) => fulfillWith(route, 'monitor/dq.ok'))
  await page.route('**/api/market/kline?*', (route) => fulfillWith(route, 'market/kline.btc'))
  const data: Readonly<Record<string, unknown>> = {
    'report/': analysisCapture('report'),
    'timeframe/confluence': analysisCapture('confluence'),
    'risk/decision': riskWithUnknownPosition(),
    'model/signals': { timeframe: '1m', items: [{ ts: '2026-10-20T09:44:00', signal: 'HOLD', score: 0.49 }] },
    'model/governance': analysisCapture('governance'),
    'model/drift': { items: [] },
    'model/outcomes': analysisCapture('outcomes'),
  }
  await page.route('**/api/analysis/**', async (route) => {
    const path = new URL(route.request().url()).pathname
    const hit = Object.entries(data).find(([key]) => path.includes(key))
    // An empty backend: every object empty, every list empty.
    await route.fulfill(json(empty || hit === undefined ? (path.includes('/model/') ? { items: [] } : {}) : hit[1]))
  })
  return { errors }
}

test.describe('deep analysis', () => {
  test('opens on its own and keeps the pair and timeframe in the address', async ({ page }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    const { errors } = await serveAnalysis(page)
    await page.goto('/analysis')

    await expect(
      page.getByRole('list', { name: '结论' }).getByRole('link', { name: '风控：仅观察，门禁 未知' }),
    ).toBeVisible()
    const risk = page.getByRole('region', { name: '实时风控决策' })
    await expect(risk.getByRole('region', { name: '预交易门禁' })).toContainText('预交易门禁 未知（不允许下单）')
    await expect(risk).toContainText('意图 不交易 · 行情方向 上涨 · 置信度 82.6 / 100')
    await expect(risk).toContainText('VaR 95未提供')
    await page.getByRole('radio', { name: '15m' }).check({ force: true })
    await expect(page).toHaveURL(/tf=15m/)
    await page.getByRole('combobox', { name: '交易对' }).selectOption('ETH-USDT')
    await expect(page).toHaveURL(/symbol=ETH-USDT/)
    expect(errors).toEqual([])
  })

  for (const theme of ['dark', 'light'] as const) {
    test(`meets WCAG 2.1 AA with every section open in the ${theme} theme [D-A7-31→M60]`, async ({ page }) => {
      await page.setViewportSize({ width: 1440, height: 900 })
      const { errors } = await serveAnalysis(page)
      await gotoWithTheme(page, '/analysis?run=run-1', theme)
      await expect(page.getByRole('region', { name: '预交易门禁' })).toBeVisible()
      await page.getByText('市场上下文').click()
      await expect(page.getByRole('region', { name: '链上交易所流向' })).toBeVisible()
      await expect(page.getByRole('region', { name: '信号后验' })).toContainText('多个窗口')
      expect((await axe(page)).violations).toEqual([])
      expect(errors).toEqual([])
    })
  }

  test('an empty backend leaves every panel standing, without errors [D-A7-32→M60]', async ({ page }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    const { errors } = await serveAnalysis(page, true)
    await page.goto('/analysis')
    await expect(page.getByText('预交易门禁：后端没有报告门禁状态，不能视为通过。')).toBeVisible()
    await expect(page.getByRole('list', { name: '结论' }).getByRole('link', { name: /^多周期：未读取/ })).toBeVisible()
    await expect(page.getByRole('region', { name: '模型信号' })).toContainText('还没有模型信号')
    expect(errors).toEqual([])
  })

  test('fits a phone without scrolling sideways', async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    const { errors } = await serveAnalysis(page)
    await page.goto('/analysis')
    await expect(page.getByRole('region', { name: '预交易门禁' })).toBeVisible()
    await expect(page.getByRole('region', { name: '技术面' })).toContainText('震荡')
    expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
    expect((await axe(page)).violations).toEqual([])
    expect(errors).toEqual([])
  })
})
