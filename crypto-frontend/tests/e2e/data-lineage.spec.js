/**
 * 数据血缘（Data Lineage）E2E 测试
 *
 * 覆盖 /data-lineage 页面的关键渲染与交互场景：
 * 1. 页面正确加载（GET /api/lineage/nodes 和 /api/lineage/links 均被调用）
 * 2. 图布局（Graph）模式下节点/图表容器可见
 * 3. 桑基图（Sankey）视图切换正常
 * 4. 节点数量统计显示在页面上
 * 5. API 错误时展示错误占位符
 */
import { expect, test } from '@playwright/test'
import { expectNoAccessibilityViolations } from './support/accessibility.js'

// ── Shared helpers ──────────────────────────────────────────────────────────

const bootstrapSession = async (page) => {
  await page.addInitScript(() => {
    localStorage.setItem('access_token', 'e2e-access-token')
    localStorage.setItem('token', 'e2e-access-token')
    localStorage.setItem(
      'user_profile',
      JSON.stringify({
        userId: 9002,
        tenantId: 1,
        username: 'lineage-e2e',
        displayName: 'Lineage E2E',
        roles: ['ROLE_ADMIN']
      })
    )
  })
}

const ok = (route, data) =>
  route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: 200, message: 'Success', data })
  })

const sockJsMockModule = `
  export default class SockJS {
    constructor(url) {
      this.url = url
      this.readyState = 1
    }
    close() {
      this.readyState = 3
    }
  }
`

const stompMockModule = `
  export class Client {
    constructor(options = {}) {
      this.options = options
      this.subscriptions = new Map()
    }
    activate() {
      Promise.resolve().then(() => this.options.onConnect?.({}))
    }
    deactivate() {
      this.options.onDisconnect?.()
    }
    subscribe(destination, callback) {
      const subscription = { destination, unsubscribe: () => this.subscriptions.delete(destination) }
      this.subscriptions.set(destination, { callback, subscription })
      return subscription
    }
  }
`

const refreshResponseData = {
  accessToken: 'e2e-access-token'
}

const currentUserData = {
  userId: 9002,
  tenantId: 1,
  username: 'lineage-e2e',
  displayName: 'Lineage E2E',
  roles: ['ROLE_ADMIN']
}

// ── Lineage mock data ────────────────────────────────────────────────────────

const mockNodes = [
  { id: 'binance', name: 'Binance', category: 'source', valueType: 'exchange' },
  { id: 'okx', name: 'OKX', category: 'source', valueType: 'exchange' },
  { id: 'bybit', name: 'Bybit', category: 'source', valueType: 'exchange' },
  { id: 'collector', name: 'Collector', category: 'collector', valueType: 'service' },
  { id: 'kafka', name: 'Kafka', category: 'mq', valueType: 'broker' },
  { id: 'flink', name: 'Flink', category: 'processor', valueType: 'service' },
  { id: 'clickhouse', name: 'ClickHouse', category: 'storage', valueType: 'db' },
  { id: 'api', name: 'API Service', category: 'api', valueType: 'service' }
]

const mockLinks = [
  { source: 'binance', target: 'collector', value: 1, protocol: 'WebSocket' },
  { source: 'okx', target: 'collector', value: 1, protocol: 'WebSocket' },
  { source: 'bybit', target: 'collector', value: 1, protocol: 'WebSocket' },
  { source: 'collector', target: 'kafka', value: 1, protocol: 'Kafka' },
  { source: 'kafka', target: 'flink', value: 1, protocol: 'Kafka' },
  { source: 'flink', target: 'clickhouse', value: 1, protocol: 'JDBC' },
  { source: 'clickhouse', target: 'api', value: 1, protocol: 'SQL' }
]

// ── Fixtures ─────────────────────────────────────────────────────────────────

const mockLineageApis = async (page) => {
  // 注册兜底在前，领域 mock 在后；未知后台轮询不得穿透到本地真实 API。
  await page.route(
    (url) => url.pathname.startsWith('/api/'),
    (route) => ok(route, {})
  )
  await page.route(/sockjs-client/i, (route) =>
    route.fulfill({
      status: 200,
      contentType: 'application/javascript',
      body: sockJsMockModule
    })
  )
  await page.route(/stompjs/i, (route) =>
    route.fulfill({
      status: 200,
      contentType: 'application/javascript',
      body: stompMockModule
    })
  )
  await page.route('**/ws/info**', (r) =>
    ok(r, {
      websocket: false,
      origins: ['*:*'],
      cookie_needed: false,
      entropy: 1
    })
  )
  await page.route('**/api/auth/refresh**', (r) => ok(r, refreshResponseData))
  await page.route('**/api/auth/me**', (r) => ok(r, currentUserData))
  await page.route('**/api/alerts/unread/count**', (r) => ok(r, 0))
  await page.route('**/api/lineage/nodes**', (r) => ok(r, mockNodes))
  await page.route('**/api/lineage/links**', (r) => ok(r, mockLinks))
}

// ── Tests ─────────────────────────────────────────────────────────────────────

test.describe('DataLineage 数据血缘图', () => {
  test.beforeEach(async ({ page }) => {
    await bootstrapSession(page)
    await mockLineageApis(page)
  })

  for (const endpoint of ['nodes', 'links']) {
    for (const kind of ['business', 'http']) {
      test(`${endpoint} ${kind} denial clears graph and focus until full recovery`, async ({
        page
      }) => {
        await page.addInitScript(() => localStorage.setItem('crypto-guard-theme', 'dark'))
        const errors = []
        page.on('pageerror', (error) => errors.push(error.message))
        await page.goto('/data-lineage')
        await page.addStyleTag({ content: '.el-message { transition: none !important; }' })
        const shell = page.locator('.page-shell')
        await expect(shell).toHaveAttribute('data-state', 'success')
        await page.locator('.topology-node').filter({ hasText: 'Binance' }).click()
        await expect(page.locator('.selection-summary')).toContainText('Binance')
        await page.getByRole('button', { name: '展开节点清单', exact: true }).click()
        await expect(page.locator('.node-index')).toBeVisible()
        const deniedPath = `**/api/lineage/${endpoint}**`
        await page.route(deniedPath, (route) =>
          route.fulfill({
            status: kind === 'http' ? 403 : 200,
            contentType: 'application/json',
            body: JSON.stringify({ code: 403, message: 'Forbidden' })
          })
        )
        await page.getByRole('button', { name: '刷新', exact: true }).click()
        await expect(shell).toHaveAttribute('data-state', 'permission-denied')
        await expect(page.getByText('无权访问此数据')).toBeVisible()
        await expect(page.locator('.lineage-workbench, .runtime-summary, .risk-strip')).toHaveCount(
          0
        )
        await expect(page.getByRole('button', { name: '展开节点清单', exact: true })).toBeDisabled()
        await expectNoAccessibilityViolations(page, expect)
        await page.route(deniedPath, (route) =>
          route.fulfill({
            status: 503,
            contentType: 'application/json',
            body: JSON.stringify({ code: 503, message: 'offline' })
          })
        )
        const failedRetry = page.waitForResponse(
          (response) =>
            new URL(response.url()).pathname === `/api/lineage/${endpoint}` &&
            response.status() === 503
        )
        await page.getByRole('button', { name: '重新检查权限', exact: true }).click()
        await failedRetry
        await expect(
          page.getByRole('button', { name: '重新检查权限', exact: true })
        ).not.toHaveClass(/is-loading/)
        await expect(shell).toHaveAttribute('data-state', 'permission-denied')
        await expect(page.locator('.lineage-workbench')).toHaveCount(0)
        await page.route(deniedPath, (route) =>
          ok(route, endpoint === 'nodes' ? mockNodes : mockLinks)
        )
        await page.getByRole('button', { name: '重新检查权限', exact: true }).click()
        await expect(shell).toHaveAttribute('data-state', 'success')
        await expect(page.locator('svg.lineage-topology')).toBeVisible()
        await expect(page.locator('.selection-summary, .node-index')).toHaveCount(0)
        await expect(page.getByRole('button', { name: '展开节点清单', exact: true })).toBeEnabled()
        expect(errors).toEqual([])
      })
    }
  }

  test('T01 — 页面加载并调用 lineage API', async ({ page }) => {
    const nodesCalled = page.waitForRequest('**/api/lineage/nodes**')
    const linksCalled = page.waitForRequest('**/api/lineage/links**')

    await page.goto('/data-lineage')
    await Promise.all([nodesCalled, linksCalled])

    await expect(page).not.toHaveURL(/login/)
  })

  test('T02 — Graph 模式图表容器可见', async ({ page }) => {
    await page.goto('/data-lineage')

    // 拓扑图使用可访问的 SVG（桑基图才由 ECharts canvas 渲染）。
    await expect(page.locator('svg.lineage-topology')).toBeVisible({ timeout: 10000 })
  })

  test('T03 — 节点标签显示在图中（Binance / OKX）', async ({ page }) => {
    await page.goto('/data-lineage')

    // 节点数 8，其中 "Binance" 和 "OKX" 标签应出现在页面某处
    await expect(page.locator('.topology-node').filter({ hasText: 'Binance' })).toBeVisible({
      timeout: 8000
    })
    await expect(page.locator('.topology-node').filter({ hasText: 'OKX' })).toBeVisible({
      timeout: 8000
    })
  })

  test('T04 — 切换到 Sankey 视图不崩溃', async ({ page }) => {
    await page.goto('/data-lineage')

    const sankeyBtn = page.getByText('桑基图', { exact: true })
    await expect(sankeyBtn).toBeVisible()
    await sankeyBtn.click()
    await expect(page.locator('.lineage-chart canvas')).toBeVisible()
  })

  test('T05 — 点击 Graph 视图按钮恢复关系图', async ({ page }) => {
    await page.goto('/data-lineage')
    await page.getByText('桑基图', { exact: true }).click()
    await expect(page.locator('.lineage-chart canvas')).toBeVisible()

    const graphBtn = page.getByText('拓扑图', { exact: true })
    await expect(graphBtn).toBeVisible()
    await graphBtn.click()
    await expect(page.locator('svg.lineage-topology')).toBeVisible()
  })

  test('T06 — API 错误时展示错误消息', async ({ page }) => {
    // 覆盖 mock，模拟 500 错误
    await page.route('**/api/lineage/nodes**', (r) =>
      r.fulfill({ status: 500, body: 'Internal Server Error' })
    )
    await page.route('**/api/lineage/links**', (r) =>
      r.fulfill({ status: 500, body: 'Internal Server Error' })
    )

    await page.goto('/data-lineage')

    await expect(page.locator('[data-state="error"]')).toBeVisible()
    await expect(page.locator('svg.lineage-topology')).toHaveCount(0)
    await page.route('**/api/lineage/nodes**', (route) => ok(route, mockNodes))
    await page.route('**/api/lineage/links**', (route) => ok(route, mockLinks))
    await page.getByRole('button', { name: '重试', exact: true }).click()
    await expect(page.locator('[data-state="success"]')).toBeVisible()
    await expect(page.locator('svg.lineage-topology')).toBeVisible()
  })
})
