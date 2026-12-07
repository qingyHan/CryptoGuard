import { AxeBuilder } from '@axe-core/playwright'
import { expect, type Page, type Route } from '@playwright/test'

import { test } from './fixtures'
import { gotoWithTheme } from './theme'
import { fulfillWith, serveWorkspaceShell } from './samples'

const axe = (page: Page) => new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()

type Read = 'nodes' | 'links' | 'summary'
type Answer = 'ok' | 'http-403' | 'business-403' | 'unavailable'

const fail = (route: Route, answer: Exclude<Answer, 'ok'>): Promise<void> =>
  route.fulfill({
    status: answer === 'http-403' ? 403 : answer === 'business-403' ? 200 : 503,
    contentType: 'application/json',
    body: JSON.stringify(
      answer === 'unavailable'
        ? { code: 503, message: 'Service Unavailable', success: false }
        : { code: 403, message: 'Access Denied', success: false },
    ),
  })

/** The workspace and the lineage's three reads, each answered as the test sets it; calls are counted. */
async function serveLineagePage(page: Page) {
  const answers: Record<Read, Answer> = { nodes: 'ok', links: 'ok', summary: 'ok' }
  const calls: Record<Read, number> = { nodes: 0, links: 0, summary: 0 }
  await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
  await serveWorkspaceShell(page)
  await Promise.all(
    (['nodes', 'links', 'summary'] as const).map((read) =>
      page.route(`**/api/lineage/${read}`, (route) => {
        calls[read] += 1
        const answer = answers[read]
        return answer === 'ok' ? fulfillWith(route, `lineage/${read}.captured`) : fail(route, answer)
      }),
    ),
  )
  return {
    calls,
    answer: (read: Read, answer: Answer) => {
      answers[read] = answer
    },
  }
}

test.describe('data lineage', () => {
  test('reads nodes, links and counts at once and draws the lanes [E-L7-32] [E-L7-33] [E-L7-38]', async ({ page }) => {
    const served = await serveLineagePage(page)
    await page.goto('/data-lineage')
    const drawing = page.getByRole('figure', { name: '数据血缘拓扑图' })
    await expect(drawing.getByRole('button', { name: /^Binance WS/ })).toBeVisible()
    await expect(drawing.getByRole('button', { name: /^OKX WS/ })).toBeVisible()
    expect(served.calls).toMatchObject({ nodes: 1, links: 1, summary: 1 })
    await expect(page.getByRole('link', { name: '数据血缘' })).toBeVisible()
  })

  test('selecting a node shows its chain and details, with no sankey to switch to [E-L7-34→M77]', async ({ page }) => {
    await serveLineagePage(page)
    await page.goto('/data-lineage')
    await page
      .getByRole('region', { name: /风险节点/ })
      .getByRole('button', { name: /ads_feature_snapshot_1m/ })
      .click()
    const detail = page.getByRole('complementary', { name: '节点详情' })
    await expect(detail.getByRole('heading', { name: 'ads_feature_snapshot_1m' })).toBeVisible()
    await expect(detail).toContainText('影响面：上游')
    await expect(page.getByRole('radio', { name: /桑基/ })).toHaveCount(0)
    await expect(page.locator('canvas')).toHaveCount(0)
  })

  test('uses the laptop width before selection and keeps selection when leaving fullscreen', async ({ page }) => {
    await page.setViewportSize({ width: 1552, height: 835 })
    await serveLineagePage(page)
    await page.goto('/data-lineage')
    const topology = page.getByRole('region', { name: '链路拓扑' })
    const detail = page.getByRole('complementary', { name: '节点详情' })
    await expect(detail).toHaveCount(0)
    const overviewWidth = (await topology.boundingBox())?.width ?? 0
    await topology.getByRole('button', { name: '全屏展开' }).click()
    const expanded = page.getByRole('dialog', { name: '链路拓扑全屏' })
    await expect(expanded).toBeVisible()
    const box = await expanded.boundingBox()
    expect(box?.width).toBe(1552)
    expect(box?.height).toBe(835)
    const drawing = expanded.getByRole('figure', { name: '数据血缘拓扑图' })
    await expect.poll(() => drawing.evaluate((frame) => frame.scrollWidth - frame.clientWidth)).toBe(0)
    await expect.poll(() => drawing.evaluate((frame) => frame.scrollHeight - frame.clientHeight)).toBe(0)
    await page.screenshot({ path: test.info().outputPath('lineage-fullscreen-notebook.png') })
    await drawing.getByRole('button', { name: /^DwdEtlJob/ }).click()
    await expect(drawing.getByRole('button', { name: /^DwdEtlJob/ })).toHaveAttribute('aria-pressed', 'true')
    await page.keyboard.press('Escape')
    await expect(expanded).toBeHidden()
    await expect(detail.getByRole('heading', { name: 'DwdEtlJob' })).toBeVisible()
    expect((await topology.boundingBox())?.width ?? 0).toBeLessThan(overviewWidth)
  })

  for (const read of ['nodes', 'links'] as const) {
    for (const refusal of ['http-403', 'business-403'] as const) {
      test(`${read} refused (${refusal}) hides everything until a check reads all [E-L7-10→M77] [E-L7-11] [E-L7-12]`, async ({
        page,
      }) => {
        const errors: string[] = []
        page.on('pageerror', (error) => errors.push(error.message))
        const served = await serveLineagePage(page)
        served.answer(read, refusal)
        await page.goto('/data-lineage?node=Binance%20WS')
        await expect(page.getByText('当前账号无权查看数据血缘')).toBeVisible()
        await expect(page.getByText(/节点清单/)).toHaveCount(0)
        expect((await axe(page)).violations).toEqual([])
        // A failure that is not a refusal keeps it refused, and the button is usable again.
        served.answer(read, 'unavailable')
        await page.getByRole('button', { name: '重新检查权限' }).click()
        await expect(page.getByRole('button', { name: '重新检查权限' })).toBeEnabled()
        await expect(page.getByText('当前账号无权查看数据血缘')).toBeVisible()
        served.answer(read, 'ok')
        await page.getByRole('button', { name: '重新检查权限' }).click()
        await expect(page.getByRole('figure', { name: '数据血缘拓扑图' })).toBeVisible()
        await expect(page).toHaveURL(/\/data-lineage$/)
        await expect(page.getByText('节点清单（38）')).toBeVisible()
        expect(await page.locator('details').evaluate((element) => element.hasAttribute('open'))).toBe(false)
        expect(errors).toEqual([])
      })
    }
  }

  test('nodes and links both failing is an error until a retry reads them [E-L7-35→M77]', async ({ page }) => {
    const served = await serveLineagePage(page)
    served.answer('nodes', 'unavailable')
    served.answer('links', 'unavailable')
    await page.goto('/data-lineage')
    await expect(page.getByText('血缘节点读取失败')).toBeVisible()
    await expect(page.getByRole('figure', { name: '数据血缘拓扑图' })).toHaveCount(0)
    served.answer('nodes', 'ok')
    served.answer('links', 'ok')
    await page.getByRole('button', { name: '重试' }).click()
    await expect(page.getByRole('figure', { name: '数据血缘拓扑图' })).toBeVisible()
  })

  test('draws nodes and arrowed links on the raised surface in the dark theme [E-L7-36→M77]', async ({ page }) => {
    await serveLineagePage(page)
    await gotoWithTheme(page, '/data-lineage', 'dark')
    const drawing = page.getByRole('figure', { name: '数据血缘拓扑图' })
    await expect(drawing.locator('foreignObject')).toHaveCount(38)
    expect(await drawing.locator('path[marker-end]').count()).toBe(47)
    const box = await drawing.locator('svg').boundingBox()
    expect(box?.width ?? 0).toBeGreaterThan(0)
    expect(box?.height ?? 0).toBeGreaterThan(0)
    const colours = await page.evaluate(() => {
      const probe = document.createElement('div')
      probe.className = 'bg-ink-1'
      document.body.append(probe)
      const raised = getComputedStyle(probe).backgroundColor
      probe.remove()
      return { raised, page: getComputedStyle(document.body).backgroundColor }
    })
    expect(colours.raised).not.toBe(colours.page)
    await expect(page.getByRole('region', { name: '链路拓扑' })).toHaveCSS('background-color', colours.raised)
  })

  for (const theme of ['dark', 'light'] as const) {
    test(`meets WCAG 2.1 AA with a node selected and the list open in the ${theme} theme [E-L7-37]`, async ({
      page,
    }) => {
      await serveLineagePage(page)
      await gotoWithTheme(page, '/data-lineage', theme)
      await page
        .getByRole('figure', { name: '数据血缘拓扑图' })
        .getByRole('button', { name: /^DwdEtlJob/ })
        .click()
      await page.getByText('节点清单（38）').click()
      await expect(page.getByRole('list', { name: '节点清单' })).toBeVisible()
      expect((await axe(page)).violations).toEqual([])
    })
  }

  for (const width of [375, 768, 1280]) {
    test(`fits ${String(width)} pixels, the drawing scrolling inside its frame`, async ({ page }) => {
      await page.setViewportSize({ width, height: 900 })
      await serveLineagePage(page)
      await page.goto('/data-lineage')
      await expect(page.getByRole('figure', { name: '数据血缘拓扑图' })).toBeVisible()
      expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
    })
  }
})
