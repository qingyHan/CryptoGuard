import { AxeBuilder } from '@axe-core/playwright'
import { expect, type Page } from '@playwright/test'

import { test } from './fixtures'
import { fulfillWith, serveBacktest, serveWorkspaceShell } from './samples'

const axe = (page: Page) => new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()

async function serveBacktestPage(page: Page, dataVersion?: string) {
  const errors: string[] = []
  page.on('pageerror', (error) => errors.push(error.message))
  page.on('console', (message) => {
    if (message.type() === 'error') errors.push(message.text())
  })
  await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
  await serveWorkspaceShell(page)
  const calls = await serveBacktest(page, dataVersion)
  return { ...calls, errors }
}

test.describe('backtest', () => {
  test('runs a backtest and shows its result, curve and fills [D-B7-42] [D-B7-43] [D-B7-46] [D-B7-47]', async ({
    page,
  }) => {
    const { runs, errors } = await serveBacktestPage(page)
    await page.goto('/backtest')
    await expect(page.getByRole('heading', { name: '策略回测', level: 1 })).toBeVisible()
    await expect(page.getByRole('heading', { name: '回测参数配置' })).toBeVisible()
    const strategy = page.getByRole('combobox', { name: '回测策略' })
    await strategy.focus()
    await page.keyboard.press('Enter')
    await expect(strategy.getByRole('option', { name: 'MACD 金叉死叉' })).toBeAttached()
    await page.keyboard.press('Escape')

    await page.getByRole('button', { name: '开始回测' }).click()
    await expect(page.getByRole('heading', { name: '回测结果统计' })).toBeVisible()
    expect(runs).toHaveLength(1)
    await expect(page).toHaveURL(/run=ec38359978774842b42aed75f317fb72/)
    await expect(page.getByRole('region', { name: '交易质量' })).toContainText('平仓回合21')
    const curve = page.getByRole('heading', { name: '收益曲线' }).locator('xpath=ancestor::section[1]')
    await expect(curve.locator('canvas').first()).toBeAttached()
    await expect(page.getByRole('table', { name: '成交记录' }).getByRole('row')).toHaveCount(9)
    expect(errors).toEqual([])
  })

  for (const theme of ['dark', 'light'] as const) {
    test(`meets WCAG 2.1 AA with a result and two runs compared in the ${theme} theme [D-B7-49]`, async ({ page }) => {
      await serveBacktestPage(page)
      await page.goto(
        '/backtest?run=ec38359978774842b42aed75f317fb72&compare=ec38359978774842b42aed75f317fb72,be9681004cce4c8fa08417db3029e73d',
      )
      await page.evaluate((value) => document.documentElement.setAttribute('data-theme', value), theme)
      await expect(page.getByRole('heading', { name: '回测结果统计' })).toBeVisible()
      await expect(page.getByRole('table', { name: '回测历史' }).getByRole('row')).toHaveCount(3)
      expect((await axe(page)).violations).toEqual([])
    })
  }

  for (const theme of ['dark', 'light'] as const) {
    test(`fits a phone without scrolling sideways in the ${theme} theme`, async ({ page }) => {
      const version = `bars-v1-sha256:${'a'.repeat(64)}`
      await page.setViewportSize({ width: 390, height: 844 })
      await serveBacktestPage(page, version)
      await page.goto('/backtest')
      await page.getByRole('button', { name: '开始回测' }).click()
      await expect(page.getByRole('heading', { name: '回测结果统计' })).toBeVisible()
      await expect(page.getByRole('region', { name: '运行标签' }).getByText(version, { exact: true })).toBeVisible()
      await page.evaluate((value) => document.documentElement.setAttribute('data-theme', value), theme)
      await page.screenshot({ path: test.info().outputPath(`input-version-${theme}.png`), fullPage: true })
      expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
      expect((await axe(page)).violations).toEqual([])
    })
  }
})
