import { AxeBuilder } from '@axe-core/playwright'
import { expect, type Page } from '@playwright/test'

import { capturedStream } from '../support/fixtures/chat-stream.ts'
import { test } from './fixtures'
import { fulfillWith, serveDashboard, serveWorkspaceShell } from './samples'

const QUESTION = '请结合项目运行态、数据新鲜度、质量门禁和当前行情，给出只读风险研判。'

/**
 * Serves the dashboard, replays the captured sidecar turn for whatever session the page made and
 * accepts the KPI events the answer reports.
 */
async function serveDashboardWithCopilot(page: Page): Promise<{ turns: unknown[] }> {
  const turns: unknown[] = []
  await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
  await serveWorkspaceShell(page)
  await serveDashboard(page)
  await page.route('**/api/cognition/chat/stream', async (route) => {
    const body: unknown = route.request().postDataJSON()
    turns.push(body)
    const session = typeof body === 'object' && body !== null && 'sessionId' in body ? String(body.sessionId) : ''
    await route.fulfill({ status: 200, contentType: 'text/event-stream', body: capturedStream(session) })
  })
  await page.route('**/api/cognition/kpi/event', (route) =>
    route.fulfill({ json: { code: 200, message: 'Success', data: null } }),
  )
  return { turns }
}

/** How far the page can scroll sideways, in pixels; 0 when it fits the screen. */
const sidewaysOverflow = (page: Page): Promise<number> =>
  page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)

const axe = (page: Page) => new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()

test.describe('evidence dock', () => {
  test('opens beside the dashboard with its question, sends only when asked, and shows the streamed answer', async ({
    page,
  }) => {
    const { turns } = await serveDashboardWithCopilot(page)
    await page.goto('/dashboard')
    await expect(page.getByRole('heading', { name: '运行总览', level: 1 })).toBeVisible()

    await page.getByRole('button', { name: '研判', exact: true }).click()

    const dock = page.getByRole('complementary', { name: '证据坞' })
    const composer = dock.getByRole('textbox', { name: '研判问题' })
    await expect(composer).toHaveValue(QUESTION)
    expect(turns).toHaveLength(0)

    await dock.getByRole('button', { name: '发送' }).click()

    const answer = dock.getByRole('article', { name: '研判回答' })
    await expect(answer).toContainText('LLM 推理当前降级')
    await expect(answer.getByText('项目证据 8 项')).toBeVisible()
    expect(turns).toEqual([expect.objectContaining({ symbol: 'BTC-USDT', message: QUESTION })])
    // The page itself stays usable beside the dock.
    await expect(page.getByRole('heading', { name: '运行总览', level: 1 })).toBeVisible()
  })

  for (const theme of ['dark', 'light'] as const) {
    test(`meets WCAG 2.1 AA with an answer in the dock in the ${theme} theme`, async ({ page }) => {
      await serveDashboardWithCopilot(page)
      await page.goto('/dashboard')
      await page.evaluate((value) => document.documentElement.setAttribute('data-theme', value), theme)
      await page.getByRole('button', { name: '研判', exact: true }).click()
      const dock = page.getByRole('complementary', { name: '证据坞' })
      await dock.getByRole('button', { name: '发送' }).click()
      await expect(dock.getByRole('article', { name: '研判回答' })).toBeVisible()

      const results = await axe(page)
      expect(results.violations).toEqual([])
    })
  }

  test('fits a phone without scrolling sideways, covers the page with the dock, and gives the page back when closed', async ({
    page,
  }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    await serveDashboardWithCopilot(page)
    await page.goto('/dashboard')
    await expect(page.getByRole('heading', { name: '运行总览', level: 1 })).toBeVisible()
    await expect(page.getByRole('article', { name: 'BTC 融合行情' }).getByText('67,412.50')).toBeVisible()
    expect(await sidewaysOverflow(page)).toBeLessThanOrEqual(0)

    await page.getByRole('button', { name: '研判', exact: true }).click()
    const dock = page.getByRole('dialog', { name: '证据坞' })
    await expect(dock.getByRole('textbox', { name: '研判问题' })).toHaveValue(QUESTION)
    await dock.getByRole('button', { name: '发送' }).click()
    await expect(dock.getByRole('article', { name: '研判回答' })).toBeVisible()
    expect(await sidewaysOverflow(page)).toBeLessThanOrEqual(0)
    expect((await axe(page)).violations).toEqual([])

    await dock.getByRole('button', { name: '收起证据坞' }).click()
    await expect(dock).toBeHidden()
    await expect(page.getByRole('heading', { name: '运行总览', level: 1 })).toBeVisible()
  })
})
