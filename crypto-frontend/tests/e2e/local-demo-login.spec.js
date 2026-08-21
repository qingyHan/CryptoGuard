import { expect, test } from '@playwright/test'
import { installBackendFreeBrowserMocks } from './support/backend-free-browser.js'

test('local development demo enters and survives a protected-page reload without a backend', async ({
  page
}) => {
  await page.route(
    (url) => url.pathname.startsWith('/api/'),
    async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: {} })
      })
    }
  )
  await installBackendFreeBrowserMocks(page)

  await page.goto('/login?redirect=/dashboard')
  await expect(page.getByRole('button', { name: /进入本地演示/ })).toBeVisible()
  await page.getByRole('button', { name: /进入本地演示/ }).click()

  await expect(page).toHaveURL(/\/dashboard$/)
  await expect(page.getByText('LOCAL DEMO')).toBeVisible()
  await expect(page.getByRole('heading', { name: '运行总览' })).toBeVisible()

  await page.reload()
  await expect(page).toHaveURL(/\/dashboard$/)
  await expect(page.getByText('LOCAL DEMO')).toBeVisible()
})
