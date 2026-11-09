import { AxeBuilder } from '@axe-core/playwright'
import type { Locator, Page } from '@playwright/test'
import { expect } from '@playwright/test'

import { test } from './fixtures'
import { fulfillWith, serveAlerts, serveDashboard, serveMarketBackdrop, serveWorkspaceShell } from './samples'

const REASONS = {
  'session-changed': '其他标签页的登录状态已变更，本页已清空旧会话，请重新登录。',
  'signed-out': '你已退出登录。',
  expired: '登录已过期，请重新登录。',
} as const

/** The sign-in dialog; it opens by itself when the page has a redirect or a reason. */
const signIn = (page: Page): Locator => page.getByRole('dialog', { name: '登录' })

/**
 * Answers the auth endpoints this page may call and the market scene behind the form, and records any
 * renewal it should not make.
 */
async function serveAuth(page: Page, login: 'auth/login.ok' | 'auth/login.rejected'): Promise<{ renewals: string[] }> {
  const renewals: string[] = []
  await serveMarketBackdrop(page)
  await page.route('**/api/auth/refresh', async (route) => {
    renewals.push(route.request().url())
    await fulfillWith(route, 'auth/refresh.rejected')
  })
  await page.route('**/api/auth/login', (route) => fulfillWith(route, login))
  return { renewals }
}

test.describe('login', () => {
  test('signs in and continues to the requested page', async ({ page }) => {
    const { renewals } = await serveAuth(page, 'auth/login.ok')
    await page.goto('/login?redirect=%2Falerts')

    await expect(signIn(page)).toBeVisible()
    await signIn(page).getByLabel('用户名', { exact: true }).fill('analyst')
    await signIn(page).getByLabel('密码', { exact: true }).fill('s3cret')
    const request = page.waitForRequest('**/api/auth/login')
    await signIn(page).getByRole('button', { name: '登录', exact: true }).click()

    expect((await request).postDataJSON()).toEqual({ username: 'analyst', password: 's3cret' })
    await expect(page).toHaveURL(/\/alerts$/)
    expect(renewals).toEqual([])
  })

  test('reports wrong credentials inside the form and stays on the login page', async ({ page }) => {
    await serveAuth(page, 'auth/login.rejected')
    await page.goto('/login?redirect=%2Falerts')

    await signIn(page).getByLabel('用户名', { exact: true }).fill('analyst')
    await signIn(page).getByLabel('密码', { exact: true }).fill('wrong')
    await signIn(page).getByRole('button', { name: '登录', exact: true }).click()

    await expect(page.getByRole('alert')).toHaveText('用户名或密码不正确')
    await expect(page).toHaveURL(/\/login(\?|$)/)
    await expect(signIn(page).getByRole('button', { name: '登录', exact: true })).toBeEnabled()
  })

  test('asks for both fields before sending anything', async ({ page }) => {
    let attempts = 0
    await serveMarketBackdrop(page)
    await page.route('**/api/auth/login', async (route) => {
      attempts += 1
      await fulfillWith(route, 'auth/login.ok')
    })
    await page.goto('/login')
    await page.getByRole('navigation', { name: '登录与注册' }).getByRole('button', { name: '登录' }).click()

    await signIn(page).getByRole('button', { name: '登录', exact: true }).click()

    await expect(page.getByText('请输入用户名')).toBeVisible()
    await expect(page.getByText('请输入密码')).toBeVisible()
    expect(attempts).toBe(0)
  })

  for (const [reason, message] of Object.entries(REASONS)) {
    test(`explains reason ${reason} and keeps the redirect`, async ({ page }) => {
      await serveAuth(page, 'auth/login.ok')
      await page.goto(`/login?reason=${reason}&redirect=%2Falerts`)

      await expect(page.getByRole('status')).toHaveText(message)

      await signIn(page).getByLabel('用户名', { exact: true }).fill('analyst')
      await signIn(page).getByLabel('密码', { exact: true }).fill('s3cret')
      await signIn(page).getByRole('button', { name: '登录', exact: true }).click()
      await expect(page).toHaveURL(/\/alerts$/)
    })
  }

  test('can be completed with the keyboard alone', async ({ page }) => {
    await serveAuth(page, 'auth/login.ok')
    await page.goto('/login?redirect=%2Falerts')
    const username = signIn(page).getByLabel('用户名', { exact: true })
    const password = signIn(page).getByLabel('密码', { exact: true })

    await username.focus()
    await page.keyboard.type('analyst')
    await page.keyboard.press('Tab')
    await expect(password).toBeFocused()
    await page.keyboard.type('s3cret')
    await page.keyboard.press('Tab')
    await expect(signIn(page).getByRole('button', { name: '显示密码' })).toBeFocused()
    await page.keyboard.press('Tab')
    await expect(signIn(page).getByRole('button', { name: '登录', exact: true })).toBeFocused()
    await page.keyboard.press('Enter')

    await expect(page).toHaveURL(/\/alerts$/)
  })

  test('submits with Enter from the password field', async ({ page }) => {
    await serveAuth(page, 'auth/login.ok')
    await page.goto('/login?redirect=%2Falerts')

    await signIn(page).getByLabel('用户名', { exact: true }).fill('analyst')
    await signIn(page).getByLabel('密码', { exact: true }).fill('s3cret')
    await signIn(page).getByLabel('密码', { exact: true }).press('Enter')

    await expect(page).toHaveURL(/\/alerts$/)
  })

  test('shows and hides the password', async ({ page }) => {
    await serveMarketBackdrop(page)
    await page.goto('/login')
    await page.getByRole('navigation', { name: '登录与注册' }).getByRole('button', { name: '登录' }).click()
    const password = signIn(page).getByLabel('密码', { exact: true })
    await password.fill('s3cret')

    await expect(password).toHaveAttribute('type', 'password')
    await expect(signIn(page).getByRole('button', { name: '显示密码' })).toHaveAttribute('aria-pressed', 'false')

    await signIn(page).getByRole('button', { name: '显示密码' }).click()
    await expect(password).toHaveAttribute('type', 'text')
    await expect(password).toHaveValue('s3cret')
    await expect(signIn(page).getByRole('button', { name: '显示密码' })).toHaveAttribute('aria-pressed', 'true')

    await signIn(page).getByRole('button', { name: '显示密码' }).click()
    await expect(password).toHaveAttribute('type', 'password')
    await expect(signIn(page).getByRole('button', { name: '显示密码' })).toHaveAttribute('aria-pressed', 'false')
  })

  for (const theme of ['dark', 'light'] as const) {
    test.describe(`${theme} theme`, () => {
      test('meets WCAG 2.1 AA [A-S7-34]', async ({ page }) => {
        await serveMarketBackdrop(page)
        await page.goto('/login?reason=expired&redirect=%2Falerts')
        await page.evaluate((value) => document.documentElement.setAttribute('data-theme', value), theme)
        await expect(page.getByRole('status')).toBeVisible()

        const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()
        expect(results.violations).toEqual([])
      })

      test('meets WCAG 2.1 AA while showing errors [A-S7-34]', async ({ page }) => {
        await serveAuth(page, 'auth/login.rejected')
        await page.goto('/login?redirect=%2Falerts')
        await page.evaluate((value) => document.documentElement.setAttribute('data-theme', value), theme)
        await signIn(page).getByRole('button', { name: '登录', exact: true }).click()
        await expect(page.getByText('请输入用户名')).toBeVisible()
        await signIn(page).getByLabel('用户名', { exact: true }).fill('analyst')
        await signIn(page).getByLabel('密码', { exact: true }).fill('wrong')
        await signIn(page).getByRole('button', { name: '登录', exact: true }).click()
        await expect(page.getByRole('alert')).toHaveText('用户名或密码不正确')

        const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()
        expect(results.violations).toEqual([])
      })
    })
  }
})

/**
 * Answers a tab that signs in and lands on the dashboard or the alerts: the pages' own reads first, so
 * the sign-in scene's answers, routed after them, win where both read the same prices.
 */
async function serveSignedInTab(page: Page): Promise<void> {
  await serveWorkspaceShell(page)
  await serveDashboard(page)
  await serveAlerts(page)
  await serveAuth(page, 'auth/login.ok')
}

/** Signs in on `page` from the login page it is on, as a person would. */
async function signInOn(page: Page): Promise<void> {
  await signIn(page).getByLabel('用户名', { exact: true }).fill('analyst')
  await signIn(page).getByLabel('密码', { exact: true }).fill('s3cret')
  await signIn(page).getByRole('button', { name: '登录', exact: true }).click()
}

test.describe('two tabs', () => {
  test('a signed-in tab is sent to the login page, keeping where it was, when another tab signs in', async ({
    context,
  }) => {
    const tabA = await context.newPage()
    const tabB = await context.newPage()
    await serveSignedInTab(tabA)
    await serveSignedInTab(tabB)

    await tabA.goto('/login?redirect=%2Fdashboard%3Fx%3D1')
    await signInOn(tabA)
    await expect(tabA).toHaveURL(/\/dashboard\?x=1$/)

    await tabB.goto('/login?redirect=%2Falerts')
    await signInOn(tabB)
    await expect(tabB).toHaveURL(/\/alerts$/)

    await expect(tabA).toHaveURL(/\/login\?reason=session-changed&redirect=%2Fdashboard%3Fx%3D1$/)
    await expect(tabA.getByRole('status')).toHaveText(REASONS['session-changed'])
  })

  test('a tab on the login page without a session stays put when another tab signs in', async ({ context }) => {
    const tabA = await context.newPage()
    const tabB = await context.newPage()
    await serveSignedInTab(tabA)
    await serveSignedInTab(tabB)
    await tabA.goto('/login?redirect=%2Falerts')
    await expect(signIn(tabA)).toBeVisible()
    let reloads = 0
    tabA.on('load', () => {
      reloads += 1
    })
    await signIn(tabA).getByLabel('用户名', { exact: true }).fill('typed-before')

    await tabB.goto('/login?redirect=%2Falerts')
    await signInOn(tabB)
    await expect(tabB).toHaveURL(/\/alerts$/)
    // Give the announcement time to arrive; a reload would happen within it.
    await tabA.waitForTimeout(1_000)

    expect(reloads).toBe(0)
    await expect(tabA).toHaveURL(/\/login\?redirect=%2Falerts$/)
    await expect(signIn(tabA).getByLabel('用户名', { exact: true })).toHaveValue('typed-before')
    await expect(tabA.getByText(REASONS['session-changed'])).toHaveCount(0)
  })
})

test.describe('sign-up', () => {
  test('creates an account, then signs in with the username already filled in', async ({ page }) => {
    await serveAuth(page, 'auth/login.ok')
    await page.route('**/api/auth/register', (route) => fulfillWith(route, 'auth/me.ok'))
    await page.goto('/register')
    const signUp = page.getByRole('dialog', { name: '创建账号' })

    await signUp.getByLabel('用户名', { exact: true }).fill('analyst')
    await signUp.getByLabel('密码', { exact: true }).fill('s3cret!8')
    await signUp.getByLabel('确认密码', { exact: true }).fill('s3cret!8')
    const request = page.waitForRequest('**/api/auth/register')
    await signUp.getByRole('button', { name: '创建账号', exact: true }).click()

    expect((await request).postDataJSON()).toEqual({
      username: 'analyst',
      password: 's3cret!8',
      displayName: 'analyst',
    })
    await expect(signIn(page).getByRole('status')).toHaveText('账号 analyst 已创建，请登录。')
    await expect(signIn(page).getByLabel('用户名', { exact: true })).toHaveValue('analyst')
    await signIn(page).getByLabel('密码', { exact: true }).fill('s3cret!8')
    await signIn(page).getByRole('button', { name: '登录', exact: true }).click()
    await expect(page).toHaveURL(/\/dashboard$/)
  })

  for (const theme of ['dark', 'light'] as const) {
    test(`the live market scene and the sign-up form meet WCAG 2.1 AA in the ${theme} theme [A-S7-34]`, async ({
      page,
    }) => {
      await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.rejected'))
      await serveMarketBackdrop(page)
      await page.goto('/login')
      await page.evaluate((value) => document.documentElement.setAttribute('data-theme', value), theme)
      const market = page.getByRole('region', { name: '实时行情' })
      await expect(market.getByRole('region', { name: '融合价' }).getByText('67,412.50')).toBeVisible()
      await expect(market.getByRole('list', { name: '交易所' }).getByRole('listitem')).toHaveCount(3)
      const scene = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()
      expect(scene.violations).toEqual([])

      await page.getByRole('button', { name: '免费注册' }).click()
      const signUp = page.getByRole('dialog', { name: '创建账号' })
      await signUp.getByRole('button', { name: '创建账号', exact: true }).click()
      await expect(signUp.getByText('请输入用户名')).toBeVisible()
      const form = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()
      expect(form.violations).toEqual([])
    })
  }
})
