/**
 * 治理工作台暗色主题契约。
 *
 * 只使用 mock API，覆盖交易对管理、存储治理与数据血缘，不执行目录同步或清理任务。
 */
import { expect, test } from '@playwright/test'
import { installBackendFreeBrowserMocks } from './support/backend-free-browser.js'
import { expectNoAccessibilityViolations } from './support/accessibility.js'
import { expectStableScreenshot } from './support/visual-regression.js'

const ok = (route, data) =>
  route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: 200, message: 'Success', data })
  })

const setupSessionAndMocks = async (page) => {
  await page.addInitScript(() => {
    localStorage.setItem('refresh_token', 'e2e-refresh-token')
    localStorage.setItem('crypto-guard-theme', 'dark')
    localStorage.setItem(
      'user_profile',
      JSON.stringify({ userId: 4005, username: 'governance-e2e', roles: ['ROLE_ADMIN'] })
    )
  })

  await page.route('**/*', async (route) => {
    const path = new URL(route.request().url()).pathname
    if (!path.startsWith('/api/')) {
      await route.continue()
      return
    }
    if (path.endsWith('/api/auth/me')) {
      return ok(route, { userId: 4005, username: 'governance-e2e', roles: ['ROLE_ADMIN'] })
    }
    if (path.endsWith('/api/auth/refresh')) {
      return ok(route, {
        accessToken: 'e2e-access-token',
        refreshToken: 'e2e-refresh-token',
        user: { userId: 4005, username: 'governance-e2e', roles: ['ROLE_ADMIN'] }
      })
    }
    if (path.endsWith('/api/alerts/unread/count')) return ok(route, { count: 0 })
    if (path.endsWith('/api/user/symbols') || path.endsWith('/api/user/preferences/symbols')) {
      return ok(route, {
        selectedSymbols: ['BTC-USDT'],
        availableSymbols: [{ symbol: 'BTC-USDT', displayName: 'BTC/USDT' }],
        maxSelectable: 20
      })
    }
    if (path.endsWith('/api/symbol-config/page')) {
      return ok(route, {
        records: [
          {
            id: 1,
            symbol: 'BTC-USDT',
            displayName: 'Bitcoin',
            baseCurrency: 'BTC',
            quoteCurrency: 'USDT',
            isActive: true,
            collectEnabled: true,
            minPrice: 0,
            maxPrice: 1000000,
            pricePrecision: 2,
            createdAt: Date.now()
          }
        ],
        total: 1
      })
    }
    if (path.endsWith('/api/symbol-config/candidates')) return ok(route, [])
    if (path.endsWith('/api/symbol-config/quote-currencies')) return ok(route, [])
    if (path.endsWith('/api/admin/storage/overview')) {
      return ok(route, {
        mysqlBytes: 1024,
        clickhouseBytes: 2048,
        dockerWslBytes: 4096,
        lakehouseBytes: 1024,
        storageRisk: {
          level: 'HEALTHY',
          auditReportStatus: 'READY',
          dockerWslUsedBytes: 4096,
          dockerWslTotalBytes: 8192,
          dockerWslUsageRate: 0.5,
          warnRate: 0.7,
          criticalRate: 0.85
        },
        latestJob: {}
      })
    }
    if (path.endsWith('/api/admin/lifecycle/policies')) return ok(route, [])
    if (path.endsWith('/api/admin/storage/usage/trend')) {
      return ok(route, [
        { ts: '2026-07-30T10:00:00Z', mysqlBytes: 1024, clickhouseBytes: 2048 },
        { ts: '2026-07-30T10:05:00Z', mysqlBytes: 1100, clickhouseBytes: 2200 }
      ])
    }
    if (path.endsWith('/api/lineage/nodes')) {
      return ok(route, [
        { id: 'source', name: 'Binance', category: 'source', layer: 0, status: 'RUNNING' },
        { id: 'ods', name: 'ODS Trades', category: 'ods', layer: 1, status: 'RUNNING' },
        { id: 'api', name: 'API Service', category: 'api', layer: 2, status: 'DEGRADED' }
      ])
    }
    if (path.endsWith('/api/lineage/links')) {
      return ok(route, [
        { source: 'Binance', target: 'ODS Trades', status: 'RUNNING' },
        { source: 'ODS Trades', target: 'API Service', status: 'DEGRADED' }
      ])
    }
    return ok(route, {})
  })
  await installBackendFreeBrowserMocks(page)
}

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

test('governance workbenches share semantic dark surfaces', async ({ page }, testInfo) => {
  const pageErrors = []
  page.on('pageerror', (error) => pageErrors.push(error.message))
  await setupSessionAndMocks(page)

  await page.goto('/symbol-management')
  await expect(page.getByRole('heading', { name: '交易对管理' })).toBeVisible()
  await expect(page.getByText('BTC-USDT', { exact: true })).toBeVisible()
  await expect(page.getByRole('main').getByText('0', { exact: true })).toBeVisible()
  await expectNoAccessibilityViolations(page, expect)
  await expectStableScreenshot(page, expect, 'symbol-management-dark.png')

  await page.goto('/storage-governance')
  await expect(page.getByRole('heading', { name: '存储治理' })).toBeVisible()
  await expect(page.locator('.risk-metric').first()).toBeVisible()
  const storageSurface = await semanticBackground(page, '.risk-metric', '--color-bg-elevated')
  expect(storageSurface.actual).toBe(storageSurface.expected)
  await expectNoAccessibilityViolations(page, expect)
  await expectStableScreenshot(page, expect, 'storage-governance-dark.png')

  await page.locator('#main-content').evaluate((element) => {
    element.scrollTop = 80
  })
  await page.getByRole('menuitem', { name: '数据血缘' }).click()
  await expect(page).toHaveURL(/\/data-lineage$/)
  await expect
    .poll(() => page.locator('#main-content').evaluate((element) => element.scrollTop))
    .toBe(0)
  await expect(page.getByRole('heading', { name: '数据血缘' })).toBeVisible()
  await expect(page.getByText('Binance', { exact: true })).toBeVisible()
  await expect(page.locator('.lineage-chart canvas')).toBeVisible()
  await page.getByText('桑基图', { exact: true }).click()
  await expect(page.locator('.lineage-chart canvas')).toBeVisible()
  await page.getByText('拓扑图', { exact: true }).click()
  const lineageCanvas = page.locator('.lineage-chart canvas')
  await expect(lineageCanvas).toBeVisible()
  const renderedGraphEvidence = await lineageCanvas.evaluate((canvas) => {
    const context = canvas.getContext('2d')
    const pixels = context.getImageData(0, 0, canvas.width, canvas.height).data
    let chromaticPixels = 0
    let opaquePixels = 0
    for (let index = 0; index < pixels.length; index += 64) {
      const red = pixels[index]
      const green = pixels[index + 1]
      const blue = pixels[index + 2]
      const alpha = pixels[index + 3]
      if (alpha > 0) opaquePixels += 1
      if (alpha > 0 && Math.max(red, green, blue) - Math.min(red, green, blue) > 35) {
        chromaticPixels += 1
      }
    }
    const styles = getComputedStyle(document.documentElement)
    return {
      chromaticPixels,
      opaquePixels,
      canvasCount: canvas.parentElement.querySelectorAll('canvas').length,
      width: canvas.width,
      height: canvas.height,
      info: styles.getPropertyValue('--color-info').trim(),
      brand: styles.getPropertyValue('--color-brand-500').trim(),
      up: styles.getPropertyValue('--color-up').trim()
    }
  })
  expect(
    renderedGraphEvidence.chromaticPixels,
    JSON.stringify(renderedGraphEvidence)
  ).toBeGreaterThan(50)
  const lineageSurface = await semanticBackground(page, '.summary-card', '--color-bg-elevated')
  expect(lineageSurface.actual).toBe(lineageSurface.expected)
  await expectNoAccessibilityViolations(page, expect)
  await expectStableScreenshot(page, expect, 'data-lineage-dark.png')

  expect(pageErrors).toEqual([])
  await page.screenshot({ path: testInfo.outputPath('data-lineage-dark.png'), fullPage: true })
})
