import { expect, type Page } from '@playwright/test'

import { test } from './fixtures'
import { fulfillWith, serveMarketBackdrop, serveWorkspaceShell } from './samples'

// The back/forward cache is off in Playwright's headless shell and by its default switches: these
// tests run the full Chromium with the cache on, as a reader's browser has it.
test.use({ channel: 'chromium', launchOptions: { ignoreDefaultArgs: ['--disable-back-forward-cache'] } })

declare global {
  interface Window {
    /** Whether the last `pageshow` restored the page from the back/forward cache. */
    restoredFromCache?: boolean
  }
}

/**
 * Signs in at /settings and settles there. Returns the reasons Chromium gives whenever it does not
 * restore the page from the cache, so a test that needs the restore says why it did not happen.
 */
async function signedInAtSettings(page: Page): Promise<string[]> {
  const notRestored: string[] = []
  const devtools = await page.context().newCDPSession(page)
  await devtools.send('Page.enable')
  devtools.on('Page.backForwardCacheNotUsed', (event) => {
    notRestored.push(...event.notRestoredExplanations.map((explanation) => explanation.reason))
  })
  await page.addInitScript(() => {
    addEventListener('pageshow', (event) => {
      window.restoredFromCache = event.persisted
    })
  })
  await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
  await page.route('**/api/auth/me', (route) => fulfillWith(route, 'auth/me.ok'))
  await serveWorkspaceShell(page)
  // The sign-in page a session that ended leads to.
  await serveMarketBackdrop(page)
  await page.goto('/settings')
  await expect(page.getByRole('heading', { name: '设置', level: 1 })).toBeVisible()
  // A page with a request still in flight is not kept in the cache: leave once it is quiet, as a reader
  // leaves a page they have read.
  await page.waitForLoadState('networkidle')
  return notRestored
}

/** Leaves the workspace for another document of the site, so the page goes into the cache. */
async function leave(page: Page): Promise<void> {
  await page.goto('/favicon.svg')
}

test.describe('a page kept in the back/forward cache', () => {
  test('comes back signed in when nothing changed while it was away', async ({ page }) => {
    const notRestored = await signedInAtSettings(page)
    await leave(page)
    await page.goBack({ waitUntil: 'commit' })
    await expect
      .poll(async () =>
        notRestored.length > 0
          ? `not restored: ${notRestored.join(', ')}`
          : await page.evaluate(() => window.restoredFromCache),
      )
      .toBe(true)
    await expect(page.getByRole('heading', { name: '设置', level: 1 })).toBeVisible()
    await expect(page).toHaveURL(/\/settings$/)
  })

  test('ends a session another tab changed while it was away, even with no announcement reaching it', async ({
    page,
    context,
  }) => {
    const notRestored = await signedInAtSettings(page)
    await leave(page)
    // Another tab changes the session marker directly: no broadcast, so nothing evicts this page.
    const other = await context.newPage()
    await other.goto('/favicon.svg')
    await other.evaluate(() => {
      localStorage.setItem('cg.session-change', 'changed-elsewhere')
    })
    await other.close()

    await page.goBack({ waitUntil: 'commit' })
    // A fresh load would renew from the refresh cookie and stay; only the restored page compares the
    // marker it left with and ends its session.
    await expect
      .poll(() => (notRestored.length > 0 ? `not restored: ${notRestored.join(', ')}` : page.url()))
      .toMatch(/\/login\?reason=session-changed&redirect=%2Fsettings$/)
    await expect(page.getByText('其他标签页的登录状态已变更，本页已清空旧会话，请重新登录。')).toBeVisible()
  })
})
