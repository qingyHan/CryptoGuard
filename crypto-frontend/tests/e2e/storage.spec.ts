import { AxeBuilder } from '@axe-core/playwright'
import { expect, type Page, type Route } from '@playwright/test'

import { test } from './fixtures'
import { gotoWithTheme, setStoredTheme } from './theme'
import { fulfillWith, serveWorkspaceShell } from './samples'

const axe = (page: Page) => new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()

const refused = (route: Route): Promise<void> =>
  route.fulfill({
    status: 403,
    contentType: 'application/json',
    body: JSON.stringify({ code: 403, message: 'Access Denied', success: false }),
  })

/** The workspace and storage governance's reads; writes are recorded and answered from samples. */
async function serveStoragePage(page: Page, options: { role?: 'admin' | 'ops' | 'user'; refuse?: boolean } = {}) {
  const writes: string[] = []
  let refuse = options.refuse === true
  const refresh = { admin: 'auth/refresh.admin', ops: 'auth/refresh.ops', user: 'auth/refresh.ok' } as const
  await page.route('**/api/auth/refresh', (route) => fulfillWith(route, refresh[options.role ?? 'admin']))
  await serveWorkspaceShell(page)
  await page.route('**/api/admin/storage/overview', (route) =>
    refuse ? refused(route) : fulfillWith(route, 'storage/overview.captured'),
  )
  await page.route('**/api/admin/storage/usage/trend?*', (route) => fulfillWith(route, 'storage/trend.captured'))
  await page.route('**/api/admin/lifecycle/policies', (route) => fulfillWith(route, 'storage/policies.captured'))
  await page.route('**/api/admin/lifecycle/jobs/run', async (route) => {
    writes.push(route.request().postData() ?? '')
    await fulfillWith(route, 'storage/preview.ok')
  })
  await page.route('**/api/admin/lifecycle/policies/*', async (route) => {
    writes.push(route.request().url())
    await fulfillWith(route, 'storage/policy-saved.ok')
  })
  return {
    writes,
    allow: () => {
      refuse = false
    },
  }
}

test.describe('storage governance', () => {
  test('sends a plain account to the overview [E-G7-29]', async ({ page }) => {
    await serveStoragePage(page, { role: 'user' })
    await page.goto('/storage-governance')
    await expect(page).toHaveURL(/\/dashboard$/)
  })

  test('while refused cannot clean up and sends nothing; a recheck restores it [E-G7-30] [E-G7-31]', async ({
    page,
  }) => {
    const served = await serveStoragePage(page, { role: 'ops', refuse: true })
    await page.goto('/storage-governance')
    await expect(page.getByText('当前账号无权查看存储治理数据')).toBeVisible()
    await expect(page.getByRole('button', { name: '执行清理' })).toBeDisabled()
    await expect(page.getByRole('region', { name: '容量与风险' })).toHaveCount(0)
    served.allow()
    await page.getByRole('button', { name: '重新检查权限' }).click()
    await expect(page.getByRole('region', { name: '容量与风险' })).toBeVisible()
    await expect(page.getByRole('button', { name: '执行清理' })).toBeEnabled()
    expect(served.writes).toEqual([])
  })

  test('draws the volume against its thresholds and runs the dry run from the clean-up', async ({ page }) => {
    const served = await serveStoragePage(page, { role: 'ops' })
    await page.goto('/storage-governance')
    const chart = page.getByRole('figure', { name: '数据卷用量趋势' })
    await expect(chart.locator('canvas').first()).toBeVisible()
    expect(await chart.evaluate((element) => element.getBoundingClientRect().height)).toBeGreaterThan(200)
    await page.getByRole('button', { name: '执行清理' }).click()
    const dialog = page.getByRole('dialog', { name: '保留期清理' })
    await dialog.getByRole('button', { name: '开始演练' }).click()
    await expect(dialog.getByText('演练完成，未删除任何数据。')).toBeVisible()
    await dialog.getByRole('button', { name: '下一步' }).click()
    await expect(dialog.getByRole('button', { name: '执行清理' })).toBeDisabled()
    expect(served.writes).toEqual(['{"jobType":"RETENTION_CYCLE","force":true,"dryRun":true}'])
  })

  test('the panels sit on the raised surface in the dark theme [E-G7-32→M76]', async ({ page }) => {
    await page.setViewportSize({ width: 1552, height: 835 })
    await serveStoragePage(page)
    await page.goto('/storage-governance')
    await expect(page.getByRole('region', { name: '容量与风险' })).toBeVisible()
    const usage = await page.getByRole('region', { name: '库表用量' }).boundingBox()
    const latest = await page.getByRole('region', { name: '最新作业' }).boundingBox()
    if (usage === null || latest === null) throw new TypeError('Storage panels are missing.')
    expect(latest.width).toBe(usage.width)
    expect(latest.y).toBeGreaterThanOrEqual(usage.y + usage.height)
    await page.screenshot({ path: test.info().outputPath('storage-light.png'), fullPage: true })
    await setStoredTheme(page, 'dark')
    const capacity = page.getByRole('region', { name: '容量与风险' })
    await expect(capacity).toBeVisible()
    const colours = await page.evaluate(() => {
      const probe = document.createElement('div')
      probe.className = 'bg-ink-1'
      document.body.append(probe)
      const raised = getComputedStyle(probe).backgroundColor
      probe.remove()
      return { raised, page: getComputedStyle(document.body).backgroundColor }
    })
    expect(colours.raised).not.toBe(colours.page)
    await expect(capacity).toHaveCSS('background-color', colours.raised)
    await expect(page.getByRole('region', { name: '库表用量' })).toHaveCSS('background-color', colours.raised)
    await page.screenshot({ path: test.info().outputPath('storage-dark.png'), fullPage: true })
  })

  test('opens at the top when reached from a page scrolled down [E-G7-33]', async ({ page }) => {
    await serveStoragePage(page)
    await page.route('**/api/symbol-config/page?*', (route) => fulfillWith(route, 'symbols/page.captured'))
    await page.route('**/api/symbol-config/collectable', (route) => fulfillWith(route, 'symbols/collectable.captured'))
    await page.route('**/api/symbol-config/candidates?*', (route) => fulfillWith(route, 'symbols/candidates.captured'))
    await page.route('**/api/symbol-config/quote-currencies?*', (route) =>
      fulfillWith(route, 'symbols/quotes.captured'),
    )
    await page.goto('/storage-governance')
    await expect(page.getByRole('table', { name: 'ClickHouse 保留策略' })).toBeVisible()
    await page.mouse.wheel(0, 2000)
    await expect.poll(() => page.evaluate(() => window.scrollY)).toBeGreaterThan(0)
    await page.getByRole('link', { name: '交易对管理' }).click()
    await expect(page.getByRole('heading', { name: '交易对管理', level: 1 })).toBeVisible()
    expect(await page.evaluate(() => window.scrollY)).toBe(0)
  })

  for (const theme of ['dark', 'light'] as const) {
    test(`meets WCAG 2.1 AA with the page, the clean-up and the policy editor in the ${theme} theme`, async ({
      page,
    }) => {
      await serveStoragePage(page, { role: 'ops' })
      await gotoWithTheme(page, '/storage-governance', theme)
      await expect(page.getByRole('table', { name: 'ClickHouse 保留策略' })).toBeVisible()
      expect((await axe(page)).violations).toEqual([])
      await page.getByRole('button', { name: '执行清理' }).click()
      await expect(page.getByRole('dialog', { name: '保留期清理' })).toBeVisible()
      expect((await axe(page)).violations).toEqual([])
      await page.keyboard.press('Escape')
      await page.getByRole('button', { name: '编辑 CLICKHOUSE_DWD_TRADE_NORM' }).click()
      const editor = page.getByRole('dialog', { name: '编辑保留策略' })
      await editor.getByRole('textbox', { name: /保留天数/ }).fill('30')
      await expect(editor.getByText(/从 60 天缩短到 30 天/)).toBeVisible()
      expect((await axe(page)).violations).toEqual([])
    })
  }

  for (const width of [375, 768, 1280]) {
    test(`fits ${String(width)} pixels without scrolling sideways`, async ({ page }) => {
      await page.setViewportSize({ width, height: 900 })
      await serveStoragePage(page)
      await page.goto('/storage-governance')
      await expect(page.getByRole('table', { name: 'ClickHouse 保留策略' })).toBeVisible()
      expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
    })
  }
})
