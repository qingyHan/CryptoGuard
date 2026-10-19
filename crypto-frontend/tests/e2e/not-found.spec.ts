import { AxeBuilder } from '@axe-core/playwright'
import { expect } from '@playwright/test'

import { test } from './fixtures'

const THEMES = {
  dark: { text: 'rgb(248, 249, 251)', code: 'rgb(37, 41, 50)' },
  light: { text: 'rgb(10, 17, 32)', code: 'rgb(238, 241, 246)' },
} as const

test.describe('unknown address', () => {
  test('explains that the page does not exist', async ({ page }) => {
    await page.goto('/no-such-page')

    await expect(page.getByRole('heading', { level: 1, name: '这个页面不存在' })).toBeVisible()
    await expect(page.getByText('/no-such-page')).toBeVisible()
    await expect(page).toHaveTitle('页面不存在 · CryptoGuard')
  })

  test('renders the brand typeface rather than a fallback', async ({ page }) => {
    await page.goto('/no-such-page')
    await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
    // document.fonts.check() is true for unknown families too, so inspect the loaded faces instead.
    const loadedFamilies = await page.evaluate(async () => {
      await document.fonts.ready
      return [...document.fonts].filter((face) => face.status === 'loaded').map((face) => face.family)
    })
    expect(loadedFamilies).toContain('Geist Variable')
  })

  test('keeps the root font size at the browser default so the 4px spacing grid holds', async ({ page }) => {
    await page.goto('/no-such-page')
    await expect(page.locator('html')).toHaveCSS('font-size', '16px')
    await expect(page.locator('body')).toHaveCSS('font-size', '14px')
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
