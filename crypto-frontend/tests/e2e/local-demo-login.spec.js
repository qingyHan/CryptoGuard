import { expect, test } from '@playwright/test'
import { installBackendFreeBrowserMocks } from './support/backend-free-browser.js'

test('local development demo enters and survives a protected-page reload without a backend', async ({
  page
}) => {
  const errors = []
  const unexpectedRequests = []
  const fixtures = {
    '/api/auth/me': { userId: -1, username: 'local-demo', roles: ['ROLE_ADMIN', 'ROLE_OPS'] },
    '/api/user/symbols': { selectedSymbols: ['BTC-USDT'] },
    '/api/market/price': {},
    '/api/market/list': [],
    '/api/market/kline': { data: [], count: 0 },
    '/api/alerts/unread/count': 0,
    '/api/alerts': { records: [], total: 0 },
    '/api/monitor/overview': {},
    '/api/monitor/dq': {},
    '/api/monitor/dq/trend': [],
    '/api/monitor/sources': {},
    '/api/monitor/sources/trend': [],
    '/api/monitor/release-gate': {}
  }
  page.on('pageerror', (error) => errors.push(error.message))
  page.on('console', (message) => {
    if (/(响应.*(?:无效|格式)|接口返回空数据或无效结构)/.test(message.text()))
      errors.push(message.text())
  })
  await page.route(
    (url) => url.pathname.startsWith('/api/'),
    async (route) => {
      const path = new URL(route.request().url()).pathname
      if (!Object.hasOwn(fixtures, path)) {
        unexpectedRequests.push(path)
        await route.fulfill({ status: 500, body: 'Unmocked demo request' })
        return
      }
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({ code: 200, data: fixtures[path] })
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
  await expect(page.locator('.page-shell')).toHaveAttribute('aria-busy', 'false')

  await page.reload()
  await expect(page).toHaveURL(/\/dashboard$/)
  await expect(page.getByText('LOCAL DEMO')).toBeVisible()
  await expect(page.locator('.page-shell')).toHaveAttribute('aria-busy', 'false')
  expect(errors).toEqual([])
  expect(unexpectedRequests).toEqual([])
})
