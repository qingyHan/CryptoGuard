/** 登录、注册与 404 公开入口的暗色主题契约。 */
import { expect, test } from '@playwright/test'
import { expectStableScreenshot } from './support/visual-regression.js'

const semanticBackground = async (page, selector, token) =>
  page.evaluate(
    ({ selector: target, token: expectedToken }) => {
      const probe = document.createElement('span')
      probe.style.backgroundColor = `var(${expectedToken})`
      document.body.appendChild(probe)
      const expected = getComputedStyle(probe).backgroundColor
      probe.remove()
      return {
        actual: getComputedStyle(document.querySelector(target)).backgroundColor,
        expected
      }
    },
    { selector, token }
  )

test('public entry pages use the shared dark theme', async ({ page }, testInfo) => {
  const pageErrors = []
  page.on('pageerror', (error) => pageErrors.push(error.message))
  await page.addInitScript(() => {
    localStorage.setItem('crypto-guard-theme', 'dark')
  })

  await page.goto('/login')
  await expect(page.getByRole('heading', { name: '登录' })).toBeVisible()
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  const loginSurface = await semanticBackground(page, '.access-card', '--color-bg-card')
  expect(loginSurface.actual).toBe(loginSurface.expected)
  await expectStableScreenshot(page, expect, 'login-dark.png')

  await page.getByLabel('身份凭证 USERNAME').fill('')
  await page.getByLabel('访问密码 PASSWORD').focus()
  await page.getByLabel('访问密码 PASSWORD').blur()
  await page.getByRole('button', { name: '进入控制台' }).click()
  await expect(page.getByText('身份凭证不能为空')).toBeVisible()
  await expect(page.getByText('安全访问密码不能为空')).toBeVisible()

  await page.goto('/register')
  await expect(page.getByRole('heading', { name: '创建新账户' })).toBeVisible()
  const registerSurface = await semanticBackground(page, '.auth-card', '--color-bg-card')
  expect(registerSurface.actual).toBe(registerSurface.expected)
  await expectStableScreenshot(page, expect, 'register-dark.png')

  await page.goto('/route-that-does-not-exist')
  await expect(page.getByRole('heading', { name: '404' })).toBeVisible()
  const notFoundSurface = await semanticBackground(page, '.content', '--color-bg-card')
  expect(notFoundSurface.actual).toBe(notFoundSurface.expected)
  await expectStableScreenshot(page, expect, 'not-found-dark.png')

  expect(pageErrors).toEqual([])
  await page.goto('/login')
  await page.screenshot({ path: testInfo.outputPath('login-dark.png'), fullPage: true })
})
