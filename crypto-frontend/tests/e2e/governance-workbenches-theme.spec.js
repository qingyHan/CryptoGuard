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
        user: { userId: 4005, username: 'governance-e2e', roles: ['ROLE_ADMIN'] }
      })
    }
    if (path.endsWith('/api/alerts/unread/count')) return ok(route, 0)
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

const permissionPages = [
  {
    path: '/symbol-management',
    api: '/api/symbol-config/page',
    writePrefixes: ['/api/symbol-config', '/api/admin/symbols'],
    content: '.el-table',
    trigger: '查询',
    recover: '重新检查权限',
    action: '新增交易对',
    hidden: true
  },
  {
    path: '/storage-governance',
    api: '/api/admin/storage/overview',
    writePrefixes: ['/api/admin/storage', '/api/admin/lifecycle'],
    content: '.risk-metrics',
    trigger: '刷新',
    recover: '刷新',
    action: '执行清理'
  },
  {
    path: '/strategies',
    api: '/api/strategies',
    writePrefixes: ['/api/strategies'],
    content: '.el-table',
    trigger: '刷新',
    recover: '刷新',
    action: '创建策略'
  }
]

for (const kind of ['business', 'http']) {
  for (const config of permissionPages) {
    test(`${config.path} clears restricted content and recovers after ${kind} 403`, async ({
      page
    }) => {
      const pageErrors = []
      const writes = []
      page.on('pageerror', (error) => pageErrors.push(error.message))
      page.on('request', (request) => {
        const path = new URL(request.url()).pathname
        if (
          config.writePrefixes.some((prefix) => path === prefix || path.startsWith(`${prefix}/`)) &&
          ['POST', 'PUT', 'PATCH', 'DELETE'].includes(request.method())
        )
          writes.push(request.method())
      })
      await setupSessionAndMocks(page)
      if (config.path === '/strategies') {
        await page.route('**/api/strategies', (route) =>
          ok(route, [
            {
              id: 1,
              strategyName: 'Permission test',
              strategyType: 'PRICE_SPIKE',
              symbols: 'BTC-USDT',
              parameters: { threshold: 3 },
              enabled: true
            }
          ])
        )
      }
      await page.goto(config.path)
      await expect(page.locator('.page-shell')).toHaveAttribute('data-state', 'success')
      await expect(page.locator(config.content)).toBeVisible()
      const deny = (route) =>
        route.fulfill({
          status: kind === 'http' ? 403 : 200,
          contentType: 'application/json',
          body: JSON.stringify({ code: 403, message: 'Forbidden' })
        })
      const endpoint = (url) => url.pathname === config.api
      await page.route(endpoint, deny)
      await page.getByRole('button', { name: config.trigger, exact: true }).click()
      await expect(page.locator('.page-shell')).toHaveAttribute('data-state', 'permission-denied')
      await expect(page.getByText('无权访问此数据')).toBeVisible()
      await expect(page.locator(config.content)).toHaveCount(0)
      const action = page.getByRole('button', { name: config.action, exact: true })
      if (config.hidden) await expect(action).toHaveCount(0)
      else await expect(action).toBeDisabled()
      await expectNoAccessibilityViolations(page, expect)
      await page.unroute(endpoint, deny)
      await page.getByRole('button', { name: config.recover, exact: true }).click()
      await expect(page.locator('.page-shell')).toHaveAttribute('data-state', 'success')
      await expect(page.locator(config.content)).toBeVisible()
      await expect(action).toBeEnabled()
      await expect(page.getByText('无权访问此数据')).toHaveCount(0)
      expect(writes).toEqual([])
      expect(pageErrors).toEqual([])
    })
  }
}

test('candidate refresh clears selection and exposes real loading feedback', async ({ page }) => {
  await setupSessionAndMocks(page)
  let pause = false
  let fail = false
  let release
  const gate = new Promise((resolve) => {
    release = resolve
  })
  await page.route('**/api/symbol-config/candidates?*', async (route) => {
    if (pause) await gate
    if (fail) {
      await route.fulfill({ status: 503, contentType: 'application/json', body: '{}' })
      return
    }
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({
        code: 200,
        data: pause
          ? []
          : [
              {
                symbol: 'ETH-USDT',
                quoteCurrency: 'USDT',
                exchangeCount: 2,
                activeExchanges: ['okx', 'binance'],
                enabled: true
              }
            ]
      })
    })
  })
  await page.goto('/symbol-management')
  await page.getByRole('button', { name: '候选池管理', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '候选交易对池管理' })
  const table = dialog.locator('.el-table')
  await expect(table.getByText('ETH-USDT', { exact: true })).toBeVisible()
  const selection = table.locator('.el-table__body-wrapper').getByRole('checkbox')
  await selection.focus()
  await expect(selection).toBeFocused()
  await selection.press('Space')
  await expect(selection).toBeChecked()
  await expect(dialog.getByRole('button', { name: '导入选中 (1)', exact: true })).toBeEnabled()
  pause = true
  try {
    await dialog.getByRole('button', { name: '刷新候选池' }).click()
    await expect(table).toHaveAttribute('aria-busy', 'true')
    await expect(table.locator('.el-loading-mask')).toBeVisible()
    await expect(table.getByText('ETH-USDT', { exact: true })).toHaveCount(0)
    await expect(dialog.getByRole('button', { name: '导入选中 (0)', exact: true })).toBeDisabled()
  } finally {
    release()
  }
  await expect(table).toHaveAttribute('aria-busy', 'false')
  await expect(table).toHaveAttribute('data-state', 'empty')
  fail = true
  await dialog.getByRole('button', { name: '刷新候选池' }).click()
  await expect(dialog.getByText('候选池加载失败，请刷新重试', { exact: true })).toBeVisible()
  await expect(table).toHaveAttribute('data-state', 'error')
  await expect(dialog.getByRole('button', { name: '导入选中 (0)', exact: true })).toBeDisabled()
  fail = false
  await dialog.getByRole('button', { name: '刷新候选池' }).click()
  await expect(table).toHaveAttribute('data-state', 'empty')
  await expect(dialog.getByText('候选池加载失败，请刷新重试', { exact: true })).toHaveCount(0)
})

for (const width of [640, 768, 1024, 1280]) {
  test(`symbol table supports keyboard scrolling at ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 900 })
    await setupSessionAndMocks(page)
    await page.goto('/symbol-management')
    const table = page.locator('.el-table').first()
    await expect(table.getByText('BTC-USDT', { exact: true })).toBeVisible()
    const scroll = table.locator('.el-scrollbar__wrap')
    await expect(scroll).toHaveAttribute('tabindex', '0')
    await scroll.focus()
    await expect(scroll).toBeFocused()
    expect(await scroll.evaluate((node) => node.scrollWidth - node.clientWidth)).toBeGreaterThan(0)
    await page.keyboard.press('ArrowRight')
    await expect.poll(() => scroll.evaluate((node) => node.scrollLeft)).toBeGreaterThan(0)
    expect(
      await page.locator('body').evaluate((node) => node.scrollWidth <= window.innerWidth)
    ).toBe(true)
  })
}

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

  await page.locator('.route-workspace').evaluate((element) => {
    element.scrollTop = 80
  })
  await page.getByRole('link', { name: '数据血缘', exact: true }).click()
  await expect(page).toHaveURL(/\/data-lineage$/)
  await expect
    .poll(() => page.locator('.route-workspace').evaluate((element) => element.scrollTop))
    .toBe(0)
  await expect(page.getByRole('heading', { name: '数据血缘' })).toBeVisible()
  await expect(page.getByText('Binance', { exact: true })).toBeVisible()
  await expect(page.locator('svg.lineage-topology')).toBeVisible()
  await page.getByText('桑基图', { exact: true }).click()
  await expect(page.locator('.lineage-chart canvas')).toBeVisible()
  await page.getByText('拓扑图', { exact: true }).click()
  const topology = page.locator('svg.lineage-topology')
  await expect(topology).toBeVisible()
  const renderedGraphEvidence = await topology.evaluate((svg) => ({
    edgeCount: svg.querySelectorAll('path[marker-end]').length,
    nodeCount: svg.querySelectorAll('.topology-node').length,
    width: Number(svg.getAttribute('width')),
    height: Number(svg.getAttribute('height'))
  }))
  expect(renderedGraphEvidence.edgeCount).toBeGreaterThan(0)
  expect(renderedGraphEvidence.nodeCount).toBeGreaterThan(0)
  expect(renderedGraphEvidence.width).toBeGreaterThan(0)
  expect(renderedGraphEvidence.height).toBeGreaterThan(0)
  const lineageSurface = await semanticBackground(page, '.summary-card', '--color-bg-elevated')
  expect(lineageSurface.actual).toBe(lineageSurface.expected)
  await expectNoAccessibilityViolations(page, expect)
  await expectStableScreenshot(page, expect, 'data-lineage-dark.png')

  expect(pageErrors).toEqual([])
  await page.screenshot({ path: testInfo.outputPath('data-lineage-dark.png'), fullPage: true })
})
