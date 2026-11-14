import { AxeBuilder } from '@axe-core/playwright'
import { expect, type Page } from '@playwright/test'

import { test } from './fixtures'
import { fulfillWith, serveBacktest, servePaper, serveWorkspaceShell } from './samples'
import { paperRecovery } from '../support/fixtures/paper-recovery'

const axe = (page: Page) => new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()
const ACCOUNT = 'd9f9508c66234b12967fc72d0bf971b9'

async function servePaperPage(page: Page, dataVersion?: string) {
  const errors: string[] = []
  page.on('pageerror', (error) => errors.push(error.message))
  page.on('console', (message) => {
    if (message.type() === 'error') errors.push(message.text())
  })
  await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
  await serveWorkspaceShell(page)
  await serveBacktest(page, dataVersion)
  const calls = await servePaper(page, dataVersion)
  return { ...calls, errors }
}

test.describe('paper trading', () => {
  for (const theme of ['dark', 'light'] as const) {
    test(`keeps the persisted gap and recovered fills readable on a phone in the ${theme} theme`, async ({ page }) => {
      await page.setViewportSize({ width: 390, height: 844 })
      await servePaperPage(page)
      await page.route('**/api/paper-trading/accounts/*', (route) =>
        route.fulfill({ json: paperRecovery('GAP', ACCOUNT, true) }),
      )
      await page.goto(`/paper-trading?accountId=${ACCOUNT}`)
      const progress = page.getByRole('region', { name: '实时恢复进度' })
      await expect(progress).toContainText('实时推进已受阻')
      await expect(progress).toContainText('收益包含离线期间的假设成交')
      await expect(page.getByText(/^离线恢复补算 · 计算于/).first()).toBeVisible()
      await page.evaluate((value) => document.documentElement.setAttribute('data-theme', value), theme)
      expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
      expect((await axe(page)).violations).toEqual([])
      await page.screenshot({ path: test.info().outputPath(`recovered-gap-${theme}.png`), fullPage: true })
    })
  }
  test('continues a backtest on paper, disclosing where it came from [D-P7-21] [D-P7-23]', async ({ page }) => {
    const { handOffs, errors } = await servePaperPage(page)
    await page.goto('/backtest?run=ec38359978774842b42aed75f317fb72')
    await page.getByRole('button', { name: '在模拟盘中继续观察' }).click()
    await expect(page).toHaveURL(new RegExp(`/paper-trading\\?accountId=${ACCOUNT}$`))
    const source = page.getByRole('complementary', { name: '来源回测' })
    await expect(source).toContainText('来源回测 ec3835997877')
    await expect(source).toContainText('数据版本 22bb18953d2149bc')
    await expect(source).toContainText('仅模拟；历史回测不代表未来表现；不会发送真实交易指令。')
    expect(handOffs).toEqual([null])

    await page.getByRole('button', { name: '拉取最新实时 Bar' }).click()
    await expect(page.getByText(/^已推进到/)).toBeVisible()
    expect(errors).toEqual([])
  })

  for (const theme of ['dark', 'light'] as const) {
    test(`meets WCAG 2.1 AA with an account and the debug confirmation in the ${theme} theme [D-P7-22→M67]`, async ({
      page,
    }) => {
      await servePaperPage(page)
      await page.goto(`/paper-trading?accountId=${ACCOUNT}`)
      await page.evaluate((value) => document.documentElement.setAttribute('data-theme', value), theme)
      await expect(page.getByRole('heading', { name: '模拟盘', level: 1 })).toBeVisible()
      await expect(page.getByRole('region', { name: '实时喂数状态' })).toBeVisible()
      expect((await axe(page)).violations).toEqual([])
      await page.getByRole('button', { name: '写入调试 Bar…' }).click()
      await expect(page.getByRole('alertdialog', { name: '切换到调试写入' })).toBeVisible()
      expect((await axe(page)).violations).toEqual([])
    })
  }

  for (const theme of ['dark', 'light'] as const) {
    test(`fits a phone without scrolling sideways in the ${theme} theme`, async ({ page }) => {
      const version = `bars-v1-sha256:${'a'.repeat(64)}`
      await page.setViewportSize({ width: 390, height: 844 })
      await servePaperPage(page, version)
      await page.goto(`/paper-trading?accountId=${ACCOUNT}`)
      await expect(page.getByRole('region', { name: '实时喂数状态' })).toBeVisible()
      await expect(page.getByRole('complementary', { name: '来源回测' })).toContainText(version)
      await expect(page.getByRole('region', { name: '运行标签' }).getByText(version, { exact: true })).toBeVisible()
      await page.evaluate((value) => document.documentElement.setAttribute('data-theme', value), theme)
      await page.screenshot({ path: test.info().outputPath(`input-version-${theme}.png`), fullPage: true })
      expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
      expect((await axe(page)).violations).toEqual([])
    })
  }
})
