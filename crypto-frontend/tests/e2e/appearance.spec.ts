import { expect } from '@playwright/test'

import { test } from './fixtures'
import { fulfillWith, serveMarketBackdrop, serveWorkspaceShell } from './samples'

const LIGHT = JSON.stringify({ theme: 'light', direction: 'red-up' })

/** A promise and the function that settles it. */
function deferred(): { promise: Promise<void>; resolve: () => void } {
  let settle: (() => void) | undefined
  const promise = new Promise<void>((resolve) => {
    settle = resolve
  })
  return { promise, resolve: () => settle?.() }
}

test.describe('appearance', () => {
  test('a stored theme is on the page before the application code has run', async ({ page }) => {
    await page.addInitScript((stored) => {
      localStorage.setItem('cg.appearance', stored)
    }, LIGHT)
    // The sign-in page draws its market scene once the code runs.
    await serveMarketBackdrop(page)
    // Hold the application bundle back: only the inline first-frame script can have run.
    const { promise: held, resolve: release } = deferred()
    await page.route(/\/assets\/index-[\w-]+\.js$/, async (route) => {
      await held
      await route.continue()
    })

    // The held module script also holds DOMContentLoaded back, so only wait for the response.
    await page.goto('/login', { waitUntil: 'commit' })
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')
    await expect(page.locator('html')).toHaveAttribute('data-direction', 'red-up')
    await expect(page.getByRole('heading', { level: 1 })).toHaveCount(0)

    release()
    await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')
  })

  test('choosing a theme in one tab changes every open tab', async ({ context }) => {
    await context.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
    await serveWorkspaceShell(context)
    const first = await context.newPage()
    const second = await context.newPage()
    await first.goto('/settings')
    await second.goto('/settings')
    await expect(second.getByRole('heading', { name: '设置', level: 1 })).toBeVisible()

    await first.getByRole('radio', { name: /^浅色/ }).check()

    await expect(first.locator('html')).toHaveAttribute('data-theme', 'light')
    await expect(second.locator('html')).toHaveAttribute('data-theme', 'light')
    await expect(second.getByRole('radio', { name: /^浅色/ })).toBeChecked()
  })
})
