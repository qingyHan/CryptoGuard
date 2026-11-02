import { AxeBuilder } from '@axe-core/playwright'
import { expect, type Page } from '@playwright/test'

import { capturedStream } from '../support/fixtures/chat-stream.ts'
import { test } from './fixtures'
import { fulfillWith, serveAlerts, serveWorkspaceShell } from './samples'

const axe = (page: Page) => new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()

const envelope = (data: unknown): string => JSON.stringify({ code: 200, message: 'Success', data })

/** A saved conversation as the sidecar lists it (captured 2026-10-21, trimmed). */
const SAVED = {
  sessionId: 'session-74cb20858d01aeee',
  userId: 54,
  symbol: 'BTC-USDT',
  title: '请先查询项目内证据，概述 BTC-USDT 当前行情与预警',
  createdAt: '2026-10-21T03:48:39.412805Z',
  updatedAt: '2026-10-21T03:48:39.441794Z',
  messageCount: 2,
}

/**
 * Serves the workspace, the saved conversations and the KPI endpoint, and replays the captured sidecar
 * turn for whatever session the page made; records the turns and every uncaught page error.
 */
async function serveCopilot(page: Page): Promise<{ turns: unknown[]; errors: Error[] }> {
  const turns: unknown[] = []
  const errors: Error[] = []
  page.on('pageerror', (error) => {
    errors.push(error)
  })
  await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
  await serveWorkspaceShell(page)
  await page.route('**/api/cognition/chat/sessions', (route) =>
    route.fulfill({ contentType: 'application/json', body: envelope([SAVED]) }),
  )
  await page.route('**/api/cognition/kpi/event', (route) =>
    route.fulfill({ contentType: 'application/json', body: envelope(null) }),
  )
  await page.route('**/api/cognition/chat/stream', async (route) => {
    const body: unknown = route.request().postDataJSON()
    turns.push(body)
    const session = typeof body === 'object' && body !== null && 'sessionId' in body ? String(body.sessionId) : ''
    await route.fulfill({ status: 200, contentType: 'text/event-stream', body: capturedStream(session) })
  })
  return { turns, errors }
}

/** How far the page can scroll, sideways and down, in pixels; 0 when it fits the screen. */
const overflow = (page: Page): Promise<{ sideways: number; down: number }> =>
  page.evaluate(() => ({
    sideways: document.documentElement.scrollWidth - window.innerWidth,
    down: document.documentElement.scrollHeight - window.innerHeight,
  }))

test.describe('investigation page', () => {
  test('opens on its own, the conversation within the screen and the saved conversations beside it [C-C7-82→M59]', async ({
    page,
  }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    const { errors } = await serveCopilot(page)
    await page.goto('/copilot')

    const conversation = page.getByRole('region', { name: '研判对话' })
    await expect(conversation.getByRole('button', { name: /深度行情诊断/ })).toBeVisible()
    await expect(
      page.getByRole('navigation', { name: '历史会话' }).getByRole('button', { name: /^请先查询/ }),
    ).toBeVisible()
    await expect(page.getByRole('button', { name: '打开证据坞' })).toHaveCount(0)
    const { down } = await overflow(page)
    expect(down).toBeLessThanOrEqual(0)
    expect(errors).toEqual([])
  })

  for (const theme of ['dark', 'light'] as const) {
    test(`replays a streamed turn: the live evidence list, then the answer with its verdict, meeting WCAG 2.1 AA in the ${theme} theme [C-C7-81]`, async ({
      page,
    }) => {
      await page.setViewportSize({ width: 1440, height: 900 })
      const { turns, errors } = await serveCopilot(page)
      await page.goto('/copilot')
      const conversation = page.getByRole('region', { name: '研判对话' })
      // The theme is set once the page is up, so the page's own start-up does not set it back.
      await expect(conversation.getByRole('button', { name: /深度行情诊断/ })).toBeVisible()
      await page.evaluate((value) => document.documentElement.setAttribute('data-theme', value), theme)
      await conversation
        .getByRole('textbox', { name: '研判问题' })
        .fill('请先查询项目内证据，概述 BTC-USDT 当前行情与预警')
      await conversation.getByRole('button', { name: '发送' }).click()

      const answer = conversation.getByRole('article', { name: '研判回答' })
      await expect(answer).toContainText('LLM 推理当前降级')
      await expect(answer.getByText('项目证据 8 项')).toBeVisible()
      expect(turns).toEqual([expect.objectContaining({ symbol: 'BTC-USDT' })])
      await answer.getByRole('button', { name: '有用' }).click()
      await expect(answer.getByRole('button', { name: '有用' })).toHaveAttribute('aria-pressed', 'true')

      expect((await axe(page)).violations).toEqual([])
      expect(errors).toEqual([])
    })
  }

  test('fits a phone: no sideways scrolling, the saved conversations in a drawer', async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    const { errors } = await serveCopilot(page)
    await page.goto('/copilot')

    await expect(
      page.getByRole('region', { name: '研判对话' }).getByRole('textbox', { name: '研判问题' }),
    ).toBeVisible()
    expect((await overflow(page)).sideways).toBeLessThanOrEqual(0)
    await page.getByRole('button', { name: '历史会话' }).click()
    await expect(
      page.getByRole('dialog', { name: '历史会话' }).getByRole('button', { name: /^请先查询/ }),
    ).toBeVisible()
    expect((await axe(page)).violations).toEqual([])
    expect(errors).toEqual([])
  })

  test('an alert handed to the investigation fills the dock’s composer and sends nothing', async ({ page }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    const { turns } = await serveCopilot(page)
    await serveAlerts(page)
    await page.goto('/alerts?alert=15')

    const dock = page.getByRole('complementary', { name: '证据坞' })
    await dock.getByRole('button', { name: '让研判解释' }).click()
    const composer = dock.getByRole('textbox', { name: '研判问题' })
    await expect(composer).not.toHaveValue('')
    await expect(dock.getByText(/预警 alert-/).first()).toBeVisible()
    expect(turns).toHaveLength(0)
  })
})
