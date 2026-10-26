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

  test('signing out asks first, then lands on the sign-in page saying so [A-W7-07→M69] [A-W7-11→M69]', async ({
    page,
  }) => {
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

  test('the sidebar holds the navigation beside a one-row top bar, and marks settings as current', async ({ page }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    await serveAuth(page)
    await page.goto('/settings')

    const sidebar = page.getByRole('complementary', { name: '侧栏' })
    await expect(sidebar.getByRole('link', { name: '设置' })).toHaveAttribute('aria-current', 'page')
    const aside = await sidebar.boundingBox()
    expect(aside?.x).toBe(0)
    expect(aside?.width).toBe(240)
    const banner = page.getByRole('banner')
    const bar = await banner.boundingBox()
    // One row: the pulse ribbon sits in the bar itself, which starts where the sidebar ends.
    expect(bar?.height).toBe(57)
    expect(bar?.x).toBe(240)
    await expect(banner.getByRole('region', { name: '脉搏条' })).toBeVisible()
    await expect(banner.getByRole('navigation')).toHaveCount(0)
    expect((await page.getByRole('main').boundingBox())?.x).toBe(240)
  })

  test('the sidebar folds to a rail that names its icons, by button and Ctrl+B, and keeps the choice [A-W7-31]', async ({
    page,
  }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    await serveAuth(page)
    await page.goto('/settings')
    const sidebar = page.getByRole('complementary', { name: '侧栏' })

    await sidebar.getByRole('button', { name: '收起侧栏' }).click()
    await expect.poll(async () => (await sidebar.boundingBox())?.width).toBe(64)
    await expect.poll(async () => (await page.getByRole('main').boundingBox())?.x).toBe(64)
    await sidebar.getByRole('link', { name: '运行总览' }).hover()
    await expect(page.getByText('运行总览', { exact: true }).last()).toBeVisible()
    const axe = new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'])
    expect((await axe.analyze()).violations).toEqual([])

    await page.reload()
    await expect(sidebar.getByRole('button', { name: '展开侧栏' })).toBeVisible()
    await page.keyboard.press('Control+b')
    await expect.poll(async () => (await sidebar.boundingBox())?.width).toBe(240)
  })

  test('the sidebar edge drags wider and narrower, and folds when dragged well past its narrowest', async ({
    page,
  }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    await serveAuth(page)
    await page.goto('/settings')
    const sidebar = page.getByRole('complementary', { name: '侧栏' })
    const edge = sidebar.getByRole('slider', { name: '调整侧栏宽度' })
    const box = await edge.boundingBox()
    if (box === null) throw new TypeError('No edge.')
    const y = box.y + box.height / 2

    await page.mouse.move(box.x + box.width / 2, y)
    await page.mouse.down()
    await page.mouse.move(300, y, { steps: 5 })
    await page.mouse.up()
    await expect.poll(async () => Math.round((await sidebar.boundingBox())?.width ?? 0)).toBeGreaterThan(290)
    const wide = Math.round((await sidebar.boundingBox())?.width ?? 0)

    const again = await edge.boundingBox()
    if (again === null) throw new TypeError('No edge.')
    await page.mouse.move(again.x + again.width / 2, y)
    await page.mouse.down()
    await page.mouse.move(80, y, { steps: 8 })
    await page.mouse.up()
    await expect.poll(async () => (await sidebar.boundingBox())?.width).toBe(64)

    // Unfolded, it comes back at the width it had.
    await sidebar.getByRole('button', { name: '展开侧栏' }).click()
    await expect.poll(async () => Math.round((await sidebar.boundingBox())?.width ?? 0)).toBe(wide)
  })

  test('folding from the width handle by keyboard leaves the focus on the toggle, not at the top of the page', async ({
    page,
  }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    await serveAuth(page)
    await page.goto('/settings')
    const sidebar = page.getByRole('complementary', { name: '侧栏' })
    await sidebar.getByRole('slider', { name: '调整侧栏宽度' }).focus()

    await page.keyboard.press('Control+b')
    await expect.poll(async () => (await sidebar.boundingBox())?.width).toBe(64)
    await expect(sidebar.getByRole('button', { name: '展开侧栏' })).toBeFocused()
  })

  test('a page that takes a moment to come shows a loading bar under the top bar, and the main area is busy', async ({
    page,
  }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    await serveAuth(page)
    await page.goto('/settings')
    await expect(page.getByRole('heading', { name: '设置', level: 1 })).toBeVisible()
    // The design walkthrough's code (a palette page) is held back until the test lets it through.
    let release: (() => void) | undefined
    const held = new Promise<void>((resolve) => {
      release = resolve
    })
    await page.route('**/assets/design-*.js', async (route) => {
      await held
      await route.continue()
    })
    const bar = page.getByRole('banner').locator('[aria-hidden="true"] > span.bg-brand')

    await page.keyboard.press('Control+k')
    await page.getByRole('dialog', { name: '命令面板' }).getByRole('combobox').fill('设计走查')
    await page.keyboard.press('Enter')
    await expect(bar).toBeVisible()
    await expect(page.getByRole('main')).toHaveAttribute('aria-busy', 'true')

    release?.()
    await expect(page.getByRole('heading', { level: 1 })).not.toHaveText('设置')
    await expect(bar).toHaveCount(0)
    await expect(page.getByRole('main')).toHaveAttribute('aria-busy', 'false')
  })

  test('with the network gone, a page that cannot load still says so, even without the error page’s own code', async ({
    page,
  }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    await serveAuth(page)
    await page.goto('/settings')
    await expect(page.getByRole('heading', { name: '设置', level: 1 })).toBeVisible()
    // Neither the page asked for nor the error page can be fetched any more.
    await page.route('**/assets/design-*.js', (route) => route.abort('internetdisconnected'))
    await page.route('**/assets/RouteError-*.js', (route) => route.abort('internetdisconnected'))

    await page.keyboard.press('Control+k')
    await page.getByRole('dialog', { name: '命令面板' }).getByRole('combobox').fill('设计走查')
    await page.keyboard.press('Enter')

    const alert = page.getByRole('alert').filter({ hasText: '网络可能已经断开' })
    await expect(alert.getByRole('heading', { name: '这一页没有打开' })).toBeVisible()
    await expect(alert.getByRole('button', { name: '重新加载' })).toBeVisible()
    // The workspace around it stays.
    await expect(page.getByRole('complementary', { name: '侧栏' })).toBeVisible()
  })

  test('on a narrow screen the navigation is a drawer that keeps focus and gives it back [A-W7-29]', async ({
    page,
  }) => {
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
  test('without a realtime link it says it is polling, and still shows prices and unread alerts [A-R7-36] [A-W7-39→M42]', async ({
    page,
  }) => {
    // Wide enough for the strip to show how the sources stand next to the price (from 1536px).
    await page.setViewportSize({ width: 1600, height: 900 })
    await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
    await serveWorkspaceShell(page)
    await page.goto('/settings')

    const strip = page.getByRole('region', { name: '脉搏条' })
    await expect(strip.getByRole('status')).toHaveText(/重连中 · 轮询|离线 · 轮询/)
    await expect(strip.getByText('67,412.50')).toBeVisible()
    await expect(strip.getByText('2 源 · 剔除 1')).toBeVisible()
    await expect(strip.getByText('12', { exact: true })).toBeVisible()
  })

  for (const [width, folded] of [
    [1024, true],
    [1280, false],
    [1440, false],
    [1440, true],
    [1536, false],
    [1700, false],
    [1920, false],
  ] as const) {
    test(`at ${String(width)} wide with the sidebar ${folded ? 'folded' : 'open'}, nothing in the strip is cut off or out of sight`, async ({
      page,
    }) => {
      await page.setViewportSize({ width, height: 900 })
      await page.addInitScript((fold) => {
        localStorage.setItem('cg.sidebar', JSON.stringify({ folded: fold, width: 240 }))
      }, folded)
      await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
      await serveWorkspaceShell(page)
      await page.goto('/settings')
      const strip = page.getByRole('region', { name: '脉搏条' })
      await expect(strip.getByText('12', { exact: true })).toBeVisible()
      await expect(strip.getByText('67,412.50')).toBeVisible()
      expect(await strip.evaluate((element) => element.scrollWidth - element.clientWidth)).toBeLessThanOrEqual(0)
    })
  }

  test('on a phone it keeps the summary and the unread count in view, with nothing scrolled out of sight', async ({
    page,
  }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
    await serveWorkspaceShell(page)
    await page.goto('/settings')

    const strip = page.getByRole('region', { name: '脉搏条' })
    await expect(strip.getByRole('button', { name: /^系统状态：/ })).toBeVisible()
    await expect(strip.getByText('12', { exact: true })).toBeVisible()
    expect(await strip.evaluate((element) => element.scrollWidth - element.clientWidth)).toBeLessThanOrEqual(0)
    expect(
      (await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()).violations,
    ).toEqual([])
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
