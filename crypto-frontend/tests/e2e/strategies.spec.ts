import { AxeBuilder } from '@axe-core/playwright'
import { expect, type Page } from '@playwright/test'

import { sample } from '../support/fixtures/samples.ts'
import { test } from './fixtures'
import { gotoWithTheme } from './theme'
import { fulfillWith, serveStrategies, serveWorkspaceShell } from './samples'

const axe = (page: Page) => new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()

async function serveStrategiesPage(page: Page) {
  await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
  await serveWorkspaceShell(page)
  return serveStrategies(page)
}

test.describe('strategies', () => {
  test('creates a strategy after the backend checks it, switches one and deletes one', async ({ page }) => {
    const { writes } = await serveStrategiesPage(page)
    await page.goto('/strategies')
    const table = page.getByRole('table', { name: '策略列表' })
    await expect(table.getByRole('row')).toHaveCount(5)

    await page.getByRole('button', { name: '新建策略' }).click()
    const drawer = page.getByRole('dialog', { name: '新建策略' })
    await drawer.getByRole('textbox', { name: /策略名称/ }).fill('BTC 暴涨（E2E）')
    await drawer.getByRole('checkbox', { name: 'BTC-USDT' }).check()
    await drawer.getByRole('button', { name: '创建' }).click()
    await expect(page.getByText('策略「B4 采样」已创建')).toBeVisible()

    await table.getByRole('switch', { name: '启用 ETH 价格暴跌预警' }).click()
    await expect.poll(() => writes).toContain('PUT /api/strategies/2/toggle?enabled=false')

    await table.getByRole('button', { name: '删除 SOL 巨鲸交易监控' }).click()
    await page.getByRole('alertdialog', { name: '删除策略' }).getByRole('button', { name: '删除' }).click()
    await expect(page.getByText('策略「SOL 巨鲸交易监控」已删除')).toBeVisible()
    expect(writes).toEqual([
      'POST /api/strategies/validate',
      'POST /api/strategies',
      'PUT /api/strategies/2/toggle?enabled=false',
      'DELETE /api/strategies/4',
    ])
  })

  for (const theme of ['dark', 'light'] as const) {
    test(`meets WCAG 2.1 AA with the list and with the editor open in the ${theme} theme`, async ({
      page,
    }, testInfo) => {
      const { writes } = await serveStrategiesPage(page)
      await gotoWithTheme(page, '/strategies', theme)
      await expect(page.getByRole('table', { name: '策略列表' }).getByRole('row')).toHaveCount(5)
      expect((await axe(page)).violations).toEqual([])

      await page.getByRole('button', { name: '编辑 BNB 交易量异常检测' }).click()
      const drawer = page.getByRole('dialog', { name: '编辑策略：BNB 交易量异常检测' })
      await drawer.getByRole('button', { name: '保存' }).waitFor()
      await drawer.getByRole('textbox', { name: /倍数/ }).fill('20')
      await drawer.getByRole('button', { name: '保存' }).click()
      await expect(drawer.getByText('倍数须在 1–10 倍之间')).toBeVisible()
      expect(writes).toEqual([])
      expect((await axe(page)).violations).toEqual([])

      await drawer.getByRole('textbox', { name: /倍数/ }).fill('1.25')
      await drawer.getByRole('textbox', { name: /策略名称/ }).fill('BNB 合法小数')
      await expect(drawer.getByText('倍数须在 1–10 倍之间')).toBeHidden()
      const screenshot = testInfo.outputPath(`strategy-decimal-${theme}.png`)
      await page.screenshot({ path: screenshot, fullPage: true })
      await testInfo.attach(`strategy-decimal-${theme}`, { path: screenshot, contentType: 'image/png' })
      const checked = page.waitForRequest((request) => request.url().endsWith('/api/strategies/validate'))
      const saved = page.waitForRequest(
        (request) => request.method() === 'PUT' && request.url().endsWith('/api/strategies/3'),
      )
      await drawer.getByRole('button', { name: '保存' }).click()
      const expected = {
        strategyName: 'BNB 合法小数',
        strategyType: 'VOLUME_ANOMALY',
        parameters: { multiplier: 1.25, baseWindow: 24 },
      }
      expect((await checked).postDataJSON()).toMatchObject(expected)
      expect((await saved).postDataJSON()).toMatchObject(expected)
      await expect(drawer).toBeHidden()
      expect(writes).toEqual(['POST /api/strategies/validate', 'PUT /api/strategies/3'])
    })
  }

  test('fits a phone without scrolling sideways, as cards', async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    await serveStrategiesPage(page)
    let reads = 0
    await page.route('**/api/strategies', (route) => {
      const { body } = sample('strategies/list.ok')
      if (typeof body !== 'object' || body === null || !('data' in body) || !Array.isArray(body.data)) {
        throw new TypeError('The strategy list sample is missing.')
      }
      const [first, ...rest] = body.data as unknown[]
      if (typeof first !== 'object' || first === null || !('strategyName' in first)) {
        throw new TypeError('The observed strategy sample is missing.')
      }
      const now = Date.now()
      const evaluation = {
        status: ++reads === 1 ? 'PARTIALLY_EVALUATED' : 'NOT_EVALUATED',
        observedAt: new Date(now - 1000).toISOString(),
        validUntil: new Date(now + 29_000).toISOString(),
        targetCount: 2,
        evaluatedTargetCount: reads === 1 ? 1 : 0,
        reasons: reads === 1 ? { QUOTE_STORE_UNAVAILABLE: 1 } : { MISSING_QUOTE: 2 },
      }
      return route.fulfill({
        json: {
          ...body,
          data: [{ ...first, evaluation }, ...rest],
        },
      })
    })
    await page.goto('/strategies')
    const cards = page.getByRole('list', { name: '策略列表' })
    await expect(cards.locator(':scope > li')).toHaveCount(4)
    const observed = cards.getByRole('listitem').filter({ hasText: 'BNB 交易量异常检测' })
    await expect(observed.getByText('最近一轮部分判定（1/2 个目标）')).toBeVisible()
    await expect(observed.getByText('报价存储不可用（1 个目标）')).toBeVisible()
    expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
    expect((await axe(page)).violations).toEqual([])
    await page.getByRole('button', { name: '刷新策略' }).click()
    await expect(observed.getByText('最近一轮未判定（0/2 个目标）')).toBeVisible()
    await expect(observed.getByText('缺少报价（2 个目标）')).toBeVisible()
  })
})
