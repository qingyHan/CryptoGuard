import { AxeBuilder } from '@axe-core/playwright'
import { expect } from '@playwright/test'

import { test } from './fixtures'

const THEMES = {
  // text-1 and ink-2 of each theme (design/palette.json).
  dark: { text: 'rgb(236, 231, 220)', code: 'rgb(41, 41, 39)' },
  light: { text: 'rgb(36, 33, 28)', code: 'rgb(237, 233, 224)' },
} as const

test.describe('unknown address', () => {
  test('explains that the page does not exist', async ({ page }) => {
    await page.goto('/no-such-page')

    await expect(page.getByRole('heading', { level: 1, name: '这个页面不存在' })).toBeVisible()
    await expect(page.getByText('/no-such-page')).toBeVisible()
    await expect(page).toHaveTitle('页面不存在 · CryptoGuard')
  })

  test('sets Times New Roman with Kai for text and with Xinwei for titles, and serves no font files', async ({
    page,
  }) => {
    await page.goto('/no-such-page')
    const heading = page.getByRole('heading', { level: 1 })
    await expect(heading).toBeVisible()
    const family = (locator: typeof heading): Promise<string> =>
      locator.evaluate((element) => getComputedStyle(element).fontFamily)
    expect(await family(page.locator('body'))).toMatch(/^"Times New Roman", Times, 楷体_GB2312/)
    expect(await family(heading)).toMatch(/^"Times New Roman", Times, 华文新魏/)
    // The faces are the reader's own: nothing is downloaded for them.
    const files = await page.evaluate(() =>
      performance.getEntriesByType('resource').filter((entry) => /\.(woff2?|ttf|otf)$/.test(entry.name)),
    )
    expect(files).toEqual([])
  })

  test('keeps the root font size at the browser default so the 4px spacing grid holds', async ({ page }) => {
    await page.goto('/no-such-page')
    await expect(page.locator('html')).toHaveCSS('font-size', '16px')
    await expect(page.locator('body')).toHaveCSS('font-size', '15px')
    // px-6 / gap-6 are six 4px steps; with a 14px root they would come out at 21px.
    await expect(page.getByRole('main')).toHaveCSS('padding-left', '24px')
    await expect(page.getByRole('main')).toHaveCSS('row-gap', '24px')
  })

  for (const [theme, colours] of Object.entries(THEMES)) {
    test.describe(`${theme} theme`, () => {
      test.beforeEach(async ({ page }) => {
        await page.goto('/no-such-page')
        await page.evaluate((value) => document.documentElement.setAttribute('data-theme', value), theme)
      })

      test('applies the design tokens', async ({ page }) => {
        await expect(page.getByRole('heading', { level: 1 })).toHaveCSS('color', colours.text)
        await expect(page.getByText('/no-such-page')).toHaveCSS('background-color', colours.code)
      })

      test('meets WCAG 2.1 AA', async ({ page }) => {
        const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()
        expect(results.violations).toEqual([])
      })
    })
  }
})
