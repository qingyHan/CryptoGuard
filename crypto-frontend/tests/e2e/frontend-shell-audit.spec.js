import { mkdirSync } from 'node:fs'
import path from 'node:path'
import { expect, test } from '@playwright/test'
import { installBackendFreeBrowserMocks } from './support/backend-free-browser.js'

const auditOutputDir = path.resolve('output/playwright/frontend-shell-audit-2026-08-25')

const ok = (route, data) =>
  route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: 200, message: 'Success', data })
  })

const bootstrapAdminSession = async (page) => {
  await page.addInitScript(() => {
    localStorage.setItem('crypto-guard-theme', 'light')
  })
}

const installShellApiMocks = async (page) => {
  const profile = {
    userId: 9100,
    tenantId: 1,
    username: 'shell-audit',
    displayName: '界面审查',
    roles: ['ROLE_ADMIN']
  }

  await page.route(
    (url) => url.pathname.startsWith('/api/'),
    async (route) => {
      const { pathname } = new URL(route.request().url())
      if (pathname === '/api/auth/me') return ok(route, profile)
      if (pathname === '/api/auth/refresh') {
        return ok(route, {
          accessToken: 'shell-audit-access-token',
          user: profile
        })
      }
      if (pathname === '/api/alerts/unread/count') return ok(route, 2)
      if (pathname === '/api/user/symbols') {
        return ok(route, { selectedSymbols: ['BTC-USDT', 'ETH-USDT'] })
      }
      if (pathname === '/api/market/list') {
        return ok(route, [
          {
            symbol: 'BTC-USDT',
            price: 65000,
            change24h: 2.5,
            volume24h: 120000,
            high24h: 66000,
            low24h: 64000,
            source: 'okx',
            dqScore: 0.98
          }
        ])
      }
      if (pathname === '/api/market/kline') return ok(route, { data: [], count: 0 })
      if (pathname === '/api/user/preferences/symbols/quote-currencies') {
        return ok(route, [{ quoteCurrency: 'USDT', symbolCount: 2 }])
      }
      if (pathname.startsWith('/api/market/funding-rates/')) {
        return ok(route, {
          symbol: decodeURIComponent(pathname.split('/').at(-1)),
          latest: null,
          history: [],
          count: 0,
          provenance: 'NO_SAMPLE'
        })
      }
      if (pathname === '/api/alerts/notifications/overview') return ok(route, { summary: {} })
      if (pathname === '/api/monitor/overview') {
        return ok(route, {
          kafka: { status: 'healthy', lag: 0, messagesPerSecond: 12.5 },
          flink: { status: 'healthy', processedPerSecond: 8.3 },
          clickhouse: { status: 'healthy', writeLatencyMs: 45 },
          collector: { connected: 3, total: 3 }
        })
      }
      if (pathname === '/api/monitor/dq') {
        return ok(route, { avgScore: 0.98, missingRate: 0.01, outlierRate: 0.02, coverage: 0.99 })
      }
      if (pathname === '/api/monitor/sources') {
        return ok(route, {
          globalCoverage: 0.99,
          degradedSymbols: 0,
          healthySymbols: 1,
          activeSymbols: 1,
          expectedSources: 3,
          status: 'RUNNING'
        })
      }
      if (pathname.includes('/trend')) return ok(route, [])
      if (pathname === '/api/monitor/release-gate') {
        return ok(route, { status: 'PASS', failures: [], dqQuarantine: { incidentStatus: 'PASS' } })
      }
      if (pathname === '/api/alerts') return ok(route, { records: [], total: 0 })
      return ok(route, {})
    }
  )
}

const horizontalCenter = (box) => box.x + box.width / 2

test.describe('应用外壳视觉与交互审查', () => {
  let contractErrors
  test.beforeEach(async ({ page }) => {
    contractErrors = []
    page.on('console', (message) => {
      if (/响应格式无效|无效结构|计价货币列表失败/.test(message.text()))
        contractErrors.push(message.text())
    })
    mkdirSync(auditOutputDir, { recursive: true })
    await bootstrapAdminSession(page)
    await installShellApiMocks(page)
    await installBackendFreeBrowserMocks(page)
  })
  test.afterEach(() => {
    expect(contractErrors).toEqual([])
  })

  test('桌面侧栏主题、收起对齐与关键反馈均可用', async ({ page }) => {
    await page.setViewportSize({ width: 1440, height: 1000 })
    await page.goto('/login?redirect=/dashboard')
    await page.getByRole('button', { name: /进入本地演示/ }).click()
    await expect(page).toHaveURL(/\/dashboard$/)
    await expect(page.getByRole('heading', { name: '运行总览' })).toBeVisible()

    const aside = page.locator('#primary-navigation')
    const bodyBackgroundLight = await page
      .locator('.main-container')
      .evaluate((node) => getComputedStyle(node).backgroundColor)
    const navBackgroundLight = await aside.evaluate(
      (node) => getComputedStyle(node).backgroundColor
    )
    await page.screenshot({
      path: path.join(auditOutputDir, '01-dashboard-light-expanded.png'),
      fullPage: true
    })

    await page.getByRole('button', { name: '折叠侧边导航' }).click()
    await expect(page.getByRole('button', { name: '展开侧边导航' })).toBeVisible()
    await expect(aside).toHaveCSS('width', '64px')

    const asideBox = await aside.boundingBox()
    const menuSectionBox = await page.locator('.menu-section').boundingBox()
    const menuBox = await page.getByRole('navigation', { name: '主导航' }).boundingBox()
    const firstMenuItemBox = await page.locator('.menu-item-custom').first().boundingBox()
    const firstMenuItemStyle = await page
      .locator('.menu-item-custom')
      .first()
      .evaluate((node) => ({
        className: node.className,
        paddingLeft: getComputedStyle(node).paddingLeft,
        paddingRight: getComputedStyle(node).paddingRight,
        justifyContent: getComputedStyle(node).justifyContent,
        children: [...node.children].map((child) => ({
          tag: child.tagName,
          className: child.className?.baseVal || child.className,
          display: getComputedStyle(child).display,
          position: getComputedStyle(child).position,
          marginLeft: getComputedStyle(child).marginLeft,
          marginRight: getComputedStyle(child).marginRight,
          width: getComputedStyle(child).width,
          left: getComputedStyle(child).left,
          transform: getComputedStyle(child).transform
        }))
      }))
    const logoBox = await page.locator('.logo-icon').boundingBox()
    const menuIconBox = await page.locator('.menu-item-custom .el-icon').first().boundingBox()
    const asideCenter = horizontalCenter(asideBox)
    const logoOffset = Math.abs(horizontalCenter(logoBox) - asideCenter)
    const menuOffset = Math.abs(horizontalCenter(menuIconBox) - asideCenter)

    await page.screenshot({
      path: path.join(auditOutputDir, '02-dashboard-light-collapsed.png'),
      fullPage: true
    })

    await page.getByRole('button', { name: /^账户设置：/ }).click()
    await page.getByRole('menuitem', { name: '系统与设置', exact: true }).click()
    await expect(page).toHaveURL(/\/settings$/)
    await page.getByRole('button', { name: /当前主题：浅色/ }).click()
    await page.getByRole('menuitem', { name: /深色/ }).click()
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
    await expect(page.locator('.theme-menu')).toBeHidden()
    await page.goto('/dashboard')
    const bodyBackgroundDark = await page
      .locator('.main-container')
      .evaluate((node) => getComputedStyle(node).backgroundColor)
    const navBackgroundDark = await aside.evaluate((node) => getComputedStyle(node).backgroundColor)
    await page.screenshot({
      path: path.join(auditOutputDir, '03-dashboard-dark-collapsed.png'),
      fullPage: true
    })

    expect(bodyBackgroundDark).not.toBe(bodyBackgroundLight)
    expect(navBackgroundDark).toBe(navBackgroundLight)
    expect(logoOffset, `收起态品牌图标偏移 ${logoOffset}px`).toBeLessThanOrEqual(1)
    expect(
      menuOffset,
      `收起态菜单图标偏移 ${menuOffset}px；布局=${JSON.stringify({ asideBox, menuSectionBox, menuBox, firstMenuItemBox, firstMenuItemStyle, menuIconBox })}`
    ).toBeLessThanOrEqual(1)

    await page.getByRole('button', { name: '展开侧边导航' }).click()
    await page.getByRole('link', { name: '行情中心', exact: true }).click()
    await expect(page).toHaveURL(/\/market$/)
    await expect(page.getByText('行情中心', { exact: true }).first()).toBeVisible()

    const alertsButton = page.getByRole('button', { name: '查看预警消息' })
    await alertsButton.hover()
    await expect(page.getByRole('tooltip', { name: '预警消息' })).toBeVisible()
    await alertsButton.click()
    await expect(page).toHaveURL(/\/alerts$/)

    await page.getByRole('button', { name: /^账户设置：/ }).click()
    await page.getByRole('menuitem', { name: '退出登录' }).click()
    const dialog = page.getByRole('dialog', { name: '退出确认' })
    await expect(dialog).toBeVisible()
    // 等待打开动效结束，确保审查截图记录的是完整不透明的最终状态。
    await page.waitForTimeout(350)
    await page.screenshot({
      path: path.join(auditOutputDir, '04-alerts-logout-dialog-dark.png'),
      fullPage: true
    })
    await dialog.getByRole('button', { name: '取消' }).click()
    await expect(dialog).toBeHidden()
    await expect(page).toHaveURL(/\/alerts$/)
  })

  test('移动侧栏品牌完整、可关闭且焦点返回触发按钮', async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    await page.goto('/login?redirect=/dashboard')
    await page.getByRole('button', { name: /进入本地演示/ }).click()
    await expect(page).toHaveURL(/\/dashboard$/)

    const toggle = page.getByRole('button', { name: '打开侧边导航' })
    await toggle.click()
    const aside = page.locator('#primary-navigation')
    await expect(aside).toHaveClass(/is-mobile-open/)
    await expect(page.getByText('CryptoGuard', { exact: true })).toBeVisible()
    await page.waitForTimeout(300)
    await expect(page.locator('.el-message')).toHaveCount(0, { timeout: 5_000 })

    const geometry = await page.evaluate(() => {
      const aside = document.querySelector('#primary-navigation').getBoundingClientRect()
      const title = document.querySelector('.logo-title').getBoundingClientRect()
      const close = document.querySelector('.mobile-close-button').getBoundingClientRect()
      return {
        asideLeft: aside.left,
        asideRight: aside.right,
        titleRight: title.right,
        closeLeft: close.left,
        viewportWidth: window.innerWidth
      }
    })
    expect(geometry.asideLeft).toBe(0)
    expect(geometry.asideRight).toBeLessThanOrEqual(geometry.viewportWidth)
    expect(geometry.titleRight).toBeLessThanOrEqual(geometry.closeLeft)

    await page.screenshot({
      path: path.join(auditOutputDir, '05-dashboard-mobile-navigation.png'),
      fullPage: true
    })

    await page.getByRole('button', { name: '关闭侧边导航' }).click()
    await expect(aside).not.toHaveClass(/is-mobile-open/)
    await expect(toggle).toBeFocused()
  })

  test('低高度桌面保留品牌、导航与系统状态，并区分全局和页面刷新语义', async ({ page }) => {
    await page.setViewportSize({ width: 1280, height: 720 })
    await page.goto('/login?redirect=/dashboard')
    await page.getByRole('button', { name: /进入本地演示/ }).click()
    await expect(page).toHaveURL(/\/dashboard$/)

    await expect(page.locator('.logo')).toBeVisible()
    await expect(page.locator('.system-status')).toBeVisible()
    const shellGeometry = await page.evaluate(() => {
      const aside = document.querySelector('#primary-navigation').getBoundingClientRect()
      const logo = document.querySelector('.logo').getBoundingClientRect()
      const status = document.querySelector('.system-status').getBoundingClientRect()
      return {
        asideTop: aside.top,
        asideBottom: aside.bottom,
        logoTop: logo.top,
        statusBottom: status.bottom
      }
    })
    expect(shellGeometry.logoTop).toBeGreaterThanOrEqual(shellGeometry.asideTop)
    expect(shellGeometry.statusBottom).toBeLessThanOrEqual(shellGeometry.asideBottom)

    await page.getByRole('link', { name: '行情中心', exact: true }).click()
    await expect(page).toHaveURL(/\/market$/)
    // 行情页不再维护重复的局部实时工具栏；状态与手动更新入口统一在全局头部。
    await expect(page.locator('.header-health')).toHaveText(/LIVE|POLLING|RECONNECT|OFFLINE/)
    await expect(page.getByRole('button', { name: '更新行情' })).toBeVisible()
    expect(await page.locator('.realtime-status-bar').count()).toBe(0)
    await page.screenshot({
      path: path.join(auditOutputDir, '06-market-low-height-polling.png'),
      fullPage: true
    })
  })
})
