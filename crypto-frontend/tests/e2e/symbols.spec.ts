import { AxeBuilder } from '@axe-core/playwright'
import { expect, type Page, type Route } from '@playwright/test'

import { test } from './fixtures'
import { fulfillWith, serveWorkspaceShell } from './samples'

const axe = (page: Page) => new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()

const refused = (route: Route): Promise<void> =>
  route.fulfill({
    status: 403,
    contentType: 'application/json',
    body: JSON.stringify({ code: 403, message: 'Access Denied', success: false }),
  })

/** The workspace and the pair configuration's reads; writes are recorded and answered from samples. */
async function serveSymbolsPage(page: Page, options: { role?: 'admin' | 'user'; refuse?: boolean } = {}) {
  const writes: string[] = []
  let refuse = options.refuse === true
  await page.route('**/api/auth/refresh', (route) =>
    fulfillWith(route, options.role === 'user' ? 'auth/refresh.ok' : 'auth/refresh.admin'),
  )
  await serveWorkspaceShell(page)
  await page.route('**/api/symbol-config/page?*', (route) =>
    refuse ? refused(route) : fulfillWith(route, 'symbols/page.captured'),
  )
  await page.route('**/api/symbol-config/collectable', (route) => fulfillWith(route, 'symbols/collectable.captured'))
  await page.route('**/api/symbol-config/candidates?*', (route) => fulfillWith(route, 'symbols/candidates.captured'))
  await page.route('**/api/symbol-config/quote-currencies?*', (route) => fulfillWith(route, 'symbols/quotes.captured'))
  await page.route('**/api/symbol-config/validate', (route) => fulfillWith(route, 'symbols/valid.ok'))
  await page.route('**/api/symbol-config/batch-import', async (route) => {
    writes.push(route.request().url())
    await fulfillWith(route, 'symbols/import.ok')
  })
  return {
    writes,
    allow: () => {
      refuse = false
    },
  }
}

test.describe('pair configuration', () => {
  test('sends a plain account to the overview [E-Y7-34]', async ({ page }) => {
    await serveSymbolsPage(page, { role: 'user' })
    await page.goto('/symbol-management')
    await expect(page).toHaveURL(/\/dashboard$/)
  })

  test('while refused offers nothing to change and sends nothing; a recheck restores it [E-Y7-35→M75] [E-Y7-36]', async ({
    page,
  }) => {
    const served = await serveSymbolsPage(page, { refuse: true })
    await page.goto('/symbol-management')
    await expect(page.getByText('当前账号无权管理交易对')).toBeVisible()
    await expect(page.getByRole('button', { name: '新增交易对' })).toHaveCount(0)
    await expect(page.getByRole('button', { name: '同步目录' })).toHaveCount(0)
    served.allow()
    await page.getByRole('button', { name: '重新检查权限' }).click()
    await expect(page.getByRole('table', { name: '已入池交易对' }).getByRole('row')).toHaveCount(5)
    expect(served.writes).toEqual([])
  })

  test('imports chosen candidates after checking each, with a summary of the check, and keeps the outcome', async ({
    page,
  }) => {
    const served = await serveSymbolsPage(page)
    await page.goto('/symbol-management?view=candidates')
    await page.getByRole('checkbox', { name: '选择 BNB-BTC' }).check()
    await page.getByRole('button', { name: '导入选中（1）' }).click()
    const dialog = page.getByRole('dialog', { name: '导入候选交易对' })
    await expect(dialog.getByText('可导入 1，校验中 0，无效 0')).toBeVisible()
    // The precheck lays out in columns: nothing in the dialog scrolls without something to focus.
    expect((await axe(page)).violations).toEqual([])
    await dialog.getByRole('button', { name: '导入 1 个' }).click()
    await expect(dialog.getByText('新增 1 个，已存在跳过 1 个，无效 1 个。')).toBeVisible()
    expect(served.writes).toHaveLength(1)
  })

  for (const theme of ['dark', 'light'] as const) {
    test(`meets WCAG 2.1 AA with both views and a dialog in the ${theme} theme`, async ({ page }) => {
      await serveSymbolsPage(page)
      await page.goto('/symbol-management')
      await page.evaluate((value) => document.documentElement.setAttribute('data-theme', value), theme)
      await expect(page.getByRole('table', { name: '已入池交易对' }).getByRole('row')).toHaveCount(5)
      expect((await axe(page)).violations).toEqual([])
      await page.getByRole('button', { name: /映射中心候选/ }).click()
      await expect(page.getByRole('table', { name: '候选交易对' }).getByRole('row')).toHaveCount(10)
      expect((await axe(page)).violations).toEqual([])
      await page.getByRole('button', { name: '同步目录' }).click()
      await expect(page.getByRole('dialog', { name: '同步交易所目录' })).toBeVisible()
      expect((await axe(page)).violations).toEqual([])
    })
  }

  for (const width of [640, 768, 1024, 1280]) {
    test(`shows the pairs whole at ${String(width)} pixels, leaving out detail columns rather than scrolling sideways [E-Y7-38→M75]`, async ({
      page,
    }) => {
      await page.setViewportSize({ width, height: 900 })
      await serveSymbolsPage(page)
      await page.goto('/symbol-management')
      const table = page.getByRole('table', { name: '已入池交易对' })
      await expect(table.getByRole('row')).toHaveCount(5)
      expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
      expect(
        await table.evaluate((element) => element.scrollWidth - (element.parentElement?.clientWidth ?? 0)),
      ).toBeLessThanOrEqual(0)
      // A table wider than its place becomes a focusable region the arrows scroll; this one never has to.
      await expect(table.locator('xpath=..')).not.toHaveAttribute('tabindex', '0')
      await expect(table.getByRole('switch', { name: 'BTC-USDT 启用状态' })).toBeVisible()
    })
  }
})
