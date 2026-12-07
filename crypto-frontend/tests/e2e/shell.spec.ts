import type { Page } from '@playwright/test'
import { expect } from '@playwright/test'

import { test } from './fixtures'
import { fulfillWith, serveWorkspaceShell } from './samples'

/** A signed-in tab on the settings page: the refresh cookie is valid and the shell's reads are answered. */
async function openSettings(page: Page): Promise<void> {
  await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
  await serveWorkspaceShell(page)
  await page.goto('/settings')
  await expect(page.getByRole('heading', { name: '设置', level: 1 })).toBeVisible()
}

test.describe('workspace shell', () => {
  test('on a phone the navigation drawer takes focus, leaves the page behind inert, and closes from its backdrop [A-W7-27] [A-W7-28]', async ({
    page,
  }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    await openSettings(page)

    await page.getByRole('button', { name: '打开导航' }).click()
    const drawer = page.getByRole('dialog', { name: '导航' })
    await expect(drawer.getByRole('link', { name: '设置' })).toBeVisible()
    await expect.poll(() => drawer.evaluate((element) => element.contains(document.activeElement))).toBe(true)
    // While the drawer is open the page behind it is out of reach of the keyboard and assistive technology.
    const behind = await page
      .locator('#main-content')
      .evaluate((main) => main.closest('[inert], [aria-hidden="true"]') !== null)
    expect(behind).toBe(true)

    const box = await drawer.boundingBox()
    if (box === null) throw new TypeError('No drawer.')
    await page.mouse.click(box.x + box.width + (390 - box.x - box.width) / 2, 420)
    await expect(drawer).toBeHidden()
    expect(await page.locator('#main-content').evaluate((main) => main.closest('[inert], [aria-hidden="true"]'))).toBe(
      null,
    )
  })

  test('folded on a desktop, every icon of the rail sits in its middle within a pixel [A-W7-32]', async ({ page }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    await openSettings(page)
    const sidebar = page.getByRole('complementary', { name: '侧栏' })
    await sidebar.getByRole('button', { name: '收起侧栏' }).click()
    await expect.poll(async () => (await sidebar.boundingBox())?.width).toBe(64)

    const offsets = await sidebar.evaluate((aside) => {
      const rail = aside.getBoundingClientRect()
      const middle = rail.left + rail.width / 2
      return [...aside.querySelectorAll('a svg, button svg')].map((icon) => {
        const box = icon.getBoundingClientRect()
        return Math.abs(box.left + box.width / 2 - middle)
      })
    })
    expect(offsets.length).toBeGreaterThan(5)
    for (const offset of offsets) expect(offset).toBeLessThanOrEqual(1)
  })

  test('the sidebar changes with the theme, like the page beside it [A-W7-34→M69]', async ({ page }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    await openSettings(page)
    const backgrounds = (): Promise<{ sidebar: string; page: string }> =>
      page.evaluate(() => {
        const aside = document.querySelector('aside[aria-label="侧栏"]')
        if (aside === null) throw new TypeError('No sidebar.')
        return {
          sidebar: getComputedStyle(aside).backgroundColor,
          page: getComputedStyle(document.documentElement).backgroundColor,
        }
      })

    await page.getByRole('region', { name: '外观' }).getByRole('radio', { name: /^浅色/ }).check()
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')
    const light = await backgrounds()
    await page.getByRole('region', { name: '外观' }).getByRole('radio', { name: /^深色/ }).check()
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
    const dark = await backgrounds()

    expect(dark.page).not.toBe(light.page)
    expect(dark.sidebar).not.toBe(light.sidebar)
  })

  test('at 720 pixels high the product mark and the system status stay in view [A-W7-37]', async ({ page }) => {
    await page.setViewportSize({ width: 1280, height: 720 })
    await openSettings(page)

    await expect(
      page.getByRole('complementary', { name: '侧栏' }).getByRole('button', { name: /^(收起|展开)侧栏$/ }),
    ).toBeInViewport()
    await expect(
      page.getByRole('region', { name: '脉搏条' }).getByRole('button', { name: /^系统状态：/ }),
    ).toBeInViewport()
  })

  test('fits desktop navigation and settings on ordinary laptops', async ({ page }) => {
    await page.setViewportSize({ width: 1552, height: 835 })
    await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ops'))
    await page.route('**/api/admin/system/consoles', (route) => fulfillWith(route, 'admin/consoles.ok'))
    await serveWorkspaceShell(page)
    await page.goto('/settings')
    const sidebar = page.getByRole('complementary', { name: '侧栏' })
    const navigation = sidebar.getByRole('navigation', { name: '主导航' })
    await expect(navigation.getByRole('link', { name: '存储治理' })).toBeVisible()
    const expectFits = async () => {
      await expect(sidebar.getByRole('link', { name: '设置' })).toBeInViewport()
      await expect.poll(() => navigation.evaluate((element) => element.scrollHeight - element.clientHeight)).toBe(0)
    }
    await expectFits()
    await page.setViewportSize({ width: 1366, height: 768 })
    await expectFits()
    await page.screenshot({ path: test.info().outputPath('navigation-notebook.png') })
    await page.setViewportSize({ width: 1366, height: 540 })
    await navigation.getByRole('link', { name: '数据血缘' }).focus()
    await expect(navigation.getByRole('link', { name: '数据血缘' })).toBeInViewport()
  })
})
