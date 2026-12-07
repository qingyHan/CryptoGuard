import { expect, type Page } from '@playwright/test'

/** Self-contained so the browser can run it before the application starts. */
function storeTheme(theme: 'dark' | 'light'): string {
  const stored = localStorage.getItem('cg.appearance')
  const previous: unknown = stored === null ? {} : JSON.parse(stored)
  const appearance = typeof previous === 'object' && previous !== null ? previous : {}
  const next = JSON.stringify({ ...appearance, theme })
  localStorage.setItem('cg.appearance', next)
  return next
}

/** Starts the page with the same stored preference the first-frame script and application read. */
export async function gotoWithTheme(page: Page, url: string, theme: 'dark' | 'light'): Promise<void> {
  await page.addInitScript(storeTheme, theme)
  await page.goto(url)
  await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
}

/** Changes an open workspace through its storage boundary, then waits for the actual transitions. */
export async function setStoredTheme(page: Page, theme: 'dark' | 'light'): Promise<void> {
  const next = await page.evaluate(storeTheme, theme)
  await page.evaluate((value) => {
    window.dispatchEvent(
      new StorageEvent('storage', { key: 'cg.appearance', newValue: value, storageArea: localStorage }),
    )
  }, next)
  await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
  await page.evaluate(async () => {
    const transitions = document.getAnimations().filter((animation) => animation instanceof CSSTransition)
    await Promise.all(
      transitions.map((transition) =>
        transition.finished.catch((error: unknown) => {
          if (!(error instanceof DOMException && error.name === 'AbortError')) throw error
        }),
      ),
    )
  })
  await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
}
