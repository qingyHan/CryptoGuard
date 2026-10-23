import { AxeBuilder } from '@axe-core/playwright'
import type { Page } from '@playwright/test'
import { expect } from '@playwright/test'

import { test } from './fixtures'
import { fulfillWith, serveMarketBackdrop, serveWorkspaceShell } from './samples'

/**
 * Answers the auth endpoints and the market scene of the sign-in page; the refresh cookie is valid
 * unless `signedIn` is false.
 */
// Chrome separates the visually hidden "账户：" from the visible name with a space.
const ACCOUNT = { name: /^账户：\s?值守分析员$/ }

async function serveAuth(page: Page, { signedIn = true }: { signedIn?: boolean } = {}): Promise<{ logouts: number }> {
  const calls = { logouts: 0 }
  await page.route('**/api/auth/refresh', (route) =>
    fulfillWith(route, signedIn ? 'auth/refresh.ok' : 'auth/refresh.rejected'),
  )
  await serveMarketBackdrop(page)
  await serveWorkspaceShell(page)
  await page.route('**/api/auth/login', (route) => fulfillWith(route, 'auth/login.ok'))
  await page.route('**/api/auth/me', (route) => fulfillWith(route, 'auth/me.ok'))
  await page.route('**/api/auth/logout', async (route) => {
    calls.logouts += 1
    await fulfillWith(route, 'auth/logout.ok')
  })
  return calls
}

test.describe('workspace', () => {
  test('a visitor without a session signs in and comes back to the page they asked for', async ({ page }) => {
    await serveAuth(page, { signedIn: false })
    await page.goto('/settings')

    await expect(page).toHaveURL(/\/login\?redirect=%2Fsettings$/)
    await page.getByLabel('用户名', { exact: true }).fill('analyst')
    await page.getByLabel('密码', { exact: true }).fill('s3cret')
    await page.getByRole('button', { name: '登录', exact: true }).click()

    await expect(page).toHaveURL(/\/settings$/)
    await expect(page.getByRole('heading', { name: '设置', level: 1 })).toBeVisible()
    await expect(page.getByRole('region', { name: '账户' }).getByText('值守分析员')).toBeVisible()
  })

  test('a reload keeps the session through the refresh cookie', async ({ page }) => {
    await serveAuth(page)
    await page.goto('/settings')

    await expect(page.getByRole('button', ACCOUNT)).toBeVisible()
    await page.reload()
    await expect(page.getByRole('heading', { name: '设置', level: 1 })).toBeVisible()
  })

  test('signing out asks first, then lands on the sign-in page saying so', async ({ page }) => {
    const calls = await serveAuth(page)
    await page.goto('/settings')

    await page.getByRole('button', ACCOUNT).click()
    await page.getByRole('menuitem', { name: '退出登录…' }).click()
    const dialog = page.getByRole('alertdialog', { name: '退出登录' })
    await expect(dialog.getByRole('button', { name: '取消' })).toBeFocused()
    await dialog.getByRole('button', { name: '退出登录' }).click()

    await expect(page).toHaveURL(/\/login\?reason=signed-out&redirect=%2Fsettings$/)
    await expect(page.getByText('你已退出登录。')).toBeVisible()
    expect(calls.logouts).toBe(1)
  })

  test('the command palette opens with Ctrl+K and moves between pages', async ({ page }) => {
    await serveAuth(page)
    await page.goto('/settings')
    await expect(page.getByRole('heading', { name: '设置', level: 1 })).toBeVisible()

    await page.keyboard.press('Control+k')
    const palette = page.getByRole('dialog', { name: '命令面板' })
    await expect(palette.getByRole('combobox')).toBeFocused()
    await page.keyboard.type('设置')
    await page.keyboard.press('Enter')
    await expect(palette).toBeHidden()
    await expect(page).toHaveURL(/\/settings$/)
  })

  test('the top bar spans the page, with the pulse ribbon under it, and marks settings as current', async ({
    page,
  }) => {
    await serveAuth(page)
    await page.goto('/settings')

    const banner = page.getByRole('banner')
    const viewport = page.viewportSize()
    expect((await banner.boundingBox())?.width).toBe(viewport?.width)
    await expect(banner.getByRole('link', { name: '设置' })).toHaveAttribute('aria-current', 'page')
    await expect(banner.getByRole('region', { name: '脉搏条' })).toBeVisible()
    // No sidebar: the page starts at the left edge under the bar.
    expect((await page.getByRole('main').boundingBox())?.x).toBe(0)
  })

  test('on a narrow screen the navigation is a drawer that keeps focus and gives it back', async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    await serveAuth(page)
    await page.goto('/settings')

    const opener = page.getByRole('button', { name: '打开导航' })
    await opener.click()
    const drawer = page.getByRole('dialog', { name: '导航' })
    await expect(drawer.getByRole('link', { name: '设置' })).toBeVisible()
    await page.keyboard.press('Escape')
    await expect(drawer).toBeHidden()
    await expect(opener).toBeFocused()
  })

  for (const theme of ['dark', 'light'] as const) {
    test(`meets WCAG 2.1 AA in the ${theme} theme, with the account menu and the palette open`, async ({ page }) => {
      await serveAuth(page)
      await page.goto('/settings')
      await page.evaluate((value) => document.documentElement.setAttribute('data-theme', value), theme)
      await expect(page.getByRole('region', { name: '账户' }).getByText('值守分析员')).toBeVisible()
      const axe = (): AxeBuilder => new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'])

      expect((await axe().analyze()).violations).toEqual([])

      await page.getByRole('button', ACCOUNT).click()
      await expect(page.getByRole('menu')).toBeVisible()
      expect((await axe().analyze()).violations).toEqual([])
      await page.keyboard.press('Escape')

      await page.keyboard.press('Control+k')
      await expect(page.getByRole('dialog', { name: '命令面板' })).toBeVisible()
      expect((await axe().analyze()).violations).toEqual([])
    })
  }
})

test.describe('design walkthrough', () => {
  for (const [theme, density] of [
    ['dark', 'comfortable'],
    ['light', 'compact'],
  ] as const) {
    test(`meets WCAG 2.1 AA in the ${theme} theme at ${density} density`, async ({ page }) => {
      await page.addInitScript(
        (stored) => {
          localStorage.setItem('cg.appearance', stored)
        },
        JSON.stringify({ theme, direction: 'green-up', density }),
      )
      await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
      await serveWorkspaceShell(page)
      await page.goto('/design')
      await expect(page.getByRole('heading', { name: '设计走查', level: 1 })).toBeVisible()
      await expect(page.locator('html')).toHaveAttribute('data-theme', theme)

      const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()
      expect(results.violations).toEqual([])
    })
  }
})

test.describe('pulse strip', () => {
  test('without a realtime link it says it is polling, and still shows prices and unread alerts', async ({ page }) => {
    await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
    await serveWorkspaceShell(page)
    await page.goto('/settings')

    const strip = page.getByRole('region', { name: '脉搏条' })
    await expect(strip.getByRole('status')).toHaveText(/重连中 · 轮询|离线 · 轮询/)
    await expect(strip.getByText('67,412.50')).toBeVisible()
    await expect(strip.getByText('2 源 · 剔除 1')).toBeVisible()
    await expect(strip.getByText('12', { exact: true })).toBeVisible()
  })

  for (const theme of ['dark', 'light'] as const) {
    test(`opens the status center from its summary, meeting WCAG 2.1 AA in the ${theme} theme`, async ({ page }) => {
      await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
      await serveWorkspaceShell(page)
      await page.goto('/settings')
      await page.evaluate((value) => document.documentElement.setAttribute('data-theme', value), theme)

      const strip = page.getByRole('region', { name: '脉搏条' })
      const summary = strip.getByRole('button', { name: /^系统状态：/ })
      await expect(summary).toHaveAccessibleName('系统状态：1 项异常')
      await summary.click()

      const center = page.getByRole('region', { name: '系统状态' })
      await expect(center.getByRole('listitem')).toHaveCount(7)
      await expect(center.getByRole('listitem').filter({ hasText: '行情源覆盖' })).toContainText('9 个交易对的来源不足')
      const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()
      expect(results.violations).toEqual([])

      await page.keyboard.press('Escape')
      await expect(center).toBeHidden()
      await expect(summary).toBeFocused()
    })
  }
})

test.describe('administrator settings', () => {
  for (const theme of ['dark', 'light'] as const) {
    test(`shows the model configuration and the consoles, meeting WCAG 2.1 AA in the ${theme} theme`, async ({
      page,
    }) => {
      await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.admin'))
      await serveWorkspaceShell(page)
      await page.route('**/api/admin/settings/ai', (route) => fulfillWith(route, 'admin/ai.ready'))
      await page.route('**/api/admin/system/consoles', (route) => fulfillWith(route, 'admin/consoles.ok'))
      await page.goto('/settings')
      await page.evaluate((value) => document.documentElement.setAttribute('data-theme', value), theme)

      await expect(page.getByRole('region', { name: 'AI 与模型' }).getByText('配置齐备，尚未验证连接')).toBeVisible()
      await expect(page.getByRole('link', { name: /^打开 Flink Web UI\s?（新标签页）$/ })).toBeVisible()

      const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()
      expect(results.violations).toEqual([])
    })
  }
})
