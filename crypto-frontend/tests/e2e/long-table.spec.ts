import { expect, type Page } from '@playwright/test'

import { sample } from '../support/fixtures/samples.ts'
import { test } from './fixtures'
import { fulfillWith, serveBacktest, serveWorkspaceShell } from './samples'

const FILLS = 10_000
const RUN = 'ec38359978774842b42aed75f317fb72'

// The trace recorder copies the page's whole DOM after every action, here after every wheel step through
// ten thousand rows: work the page itself does not do, which would be timed with it.
test.use({ trace: 'off' })

declare global {
  interface Window {
    /** Long tasks (ms) and the gaps between animation frames (ms) seen since measuring began. */
    scrollTasks?: number[]
    frameGaps?: number[]
  }
}

/** The captured result with ten thousand fills, alternating buys and sells a minute apart. */
function resultWithFills(): unknown {
  const { body } = sample('backtests/result.ok')
  const data = typeof body === 'object' && body !== null && 'data' in body ? body.data : undefined
  const base = typeof data === 'object' && data !== null ? data : {}
  const start = Date.parse('2026-10-20T00:00:00Z')
  const trades = Array.from({ length: FILLS }, (_, index) => ({
    timestamp: start + index * 60_000,
    type: index % 2 === 0 ? 'BUY' : 'SELL',
    price: 67_000 + (index % 50),
    quantity: 0.01,
    ...(index % 2 === 1 ? { profit: (index % 7) - 3 } : {}),
    signal: `第 ${String(index + 1)} 笔`,
  }))
  return { code: 200, message: 'Success', data: { ...base, trades } }
}

/**
 * How far one wheel step scrolls. A step a frame of 400 px is about 24,000 px a second, faster than a
 * hard flick, with most drawn rows still in view from one frame to the next. At 1200 px a step every
 * frame would replace every row on the screen, a rate no reader scrolls at, and the result would turn
 * on how the test's input events fall against the screen's refresh.
 */
const WHEEL_STEP = 400

/** Scrolls from where the page is to its end with the wheel, a step a frame. */
async function scrollThrough(page: Page): Promise<void> {
  const height = await page.evaluate(() => document.documentElement.scrollHeight)
  await Array.from({ length: Math.ceil(height / WHEEL_STEP) }).reduce<Promise<void>>(async (previous) => {
    await previous
    await page.mouse.wheel(0, WHEEL_STEP)
    await page.waitForTimeout(16)
  }, Promise.resolve())
}

test.describe('a long table', () => {
  test('ten thousand fills draw only the rows in view and scroll to the last at about sixty frames a second', async ({
    page,
  }) => {
    // Two passes through ten thousand rows at a step a frame (see WHEEL_STEP).
    test.setTimeout(300_000)
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
    await serveWorkspaceShell(page)
    await serveBacktest(page)
    await page.route('**/api/backtests/runs/*', (route) => route.fulfill({ json: resultWithFills() }))

    await page.goto(`/backtest?run=${RUN}`)
    const table = page.getByRole('table', { name: '成交记录' })
    await expect(table).toHaveAttribute('aria-rowcount', String(FILLS + 1))
    await table.scrollIntoViewIfNeeded()
    const drawn = table.locator('tbody tr[data-key]')
    await expect.poll(() => drawn.count()).toBeLessThan(80)

    // One pass through first, not measured: the frame rate asked for is that of scrolling once the page
    // has warmed up (its code compiled, the browser done with what ran before this test).
    await scrollThrough(page)
    await page.evaluate(() => {
      window.scrollTo(0, 0)
    })
    await table.scrollIntoViewIfNeeded()

    await page.evaluate(() => {
      window.scrollTasks = []
      window.frameGaps = []
      new PerformanceObserver((list) => {
        for (const entry of list.getEntries()) window.scrollTasks?.push(entry.duration)
      }).observe({ type: 'longtask' })
      let last = performance.now()
      const tick = (now: number): void => {
        window.frameGaps?.push(now - last)
        last = now
        requestAnimationFrame(tick)
      }
      requestAnimationFrame(tick)
    })
    // Someone scrolls through the whole table with the wheel.
    await scrollThrough(page)
    // Measured over the scroll alone, before anything else asks the page for work.
    const measured = await page.evaluate(() => ({ tasks: window.scrollTasks ?? [], gaps: window.frameGaps ?? [] }))
    const gaps = measured.gaps.slice(1).toSorted((a, b) => a - b)
    expect(measured.tasks).toEqual([])
    // About sixty frames a second: nineteen in twenty frames within 20 ms, none held up for long.
    expect(gaps[Math.floor(gaps.length * 0.95)]).toBeLessThan(20)
    expect(gaps.at(-1)).toBeLessThan(100)

    await expect(table.getByText('第 10000 笔')).toBeVisible()
    await expect.poll(() => drawn.count()).toBeLessThan(80)
  })
})
