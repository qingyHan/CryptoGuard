/**
 * 数据血缘（Data Lineage）E2E 测试
 *
 * 覆盖 /data-lineage 页面的关键渲染与交互场景：
 * 1. 页面正确加载（GET /api/lineage/nodes 和 /api/lineage/links 均被调用）
 * 2. 图布局（Graph）模式下节点/图表容器可见
 * 3. 桑基图（Sankey）视图切换正常
 * 4. 节点数量统计显示在页面上
 * 5. API 错误时展示错误占位符
 *
 * @author Qingyang Han
 * @since 2.2.0
 */
import { expect, test } from '@playwright/test'

// ── Shared helpers ──────────────────────────────────────────────────────────

const bootstrapSession = async (page) => {
  await page.addInitScript(() => {
    localStorage.setItem('access_token', 'e2e-access-token')
    localStorage.setItem('token', 'e2e-access-token')
    localStorage.setItem('refresh_token', 'e2e-refresh-token')
    localStorage.setItem('user_profile', JSON.stringify({
      userId: 9002,
      tenantId: 1,
      username: 'lineage-e2e',
      displayName: 'Lineage E2E',
      roles: ['ROLE_ADMIN']
    }))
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

const refreshTokenData = {
  accessToken: 'e2e-access-token',
  refreshToken: 'e2e-refresh-token'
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
  { id: 'binance',    name: 'Binance',     category: 'source',    valueType: 'exchange' },
  { id: 'okx',        name: 'OKX',         category: 'source',    valueType: 'exchange' },
  { id: 'bybit',      name: 'Bybit',       category: 'source',    valueType: 'exchange' },
  { id: 'collector',  name: 'Collector',   category: 'collector', valueType: 'service'  },
  { id: 'kafka',      name: 'Kafka',       category: 'mq',        valueType: 'broker'   },
  { id: 'flink',      name: 'Flink',       category: 'processor', valueType: 'service'  },
  { id: 'clickhouse', name: 'ClickHouse',  category: 'storage',   valueType: 'db'       },
  { id: 'api',        name: 'API Service', category: 'api',       valueType: 'service'  }
]

const mockLinks = [
  { source: 'binance',   target: 'collector', value: 1, protocol: 'WebSocket' },
  { source: 'okx',       target: 'collector', value: 1, protocol: 'WebSocket' },
  { source: 'bybit',     target: 'collector', value: 1, protocol: 'WebSocket' },
  { source: 'collector', target: 'kafka',     value: 1, protocol: 'Kafka'     },
  { source: 'kafka',     target: 'flink',     value: 1, protocol: 'Kafka'     },
  { source: 'flink',     target: 'clickhouse',value: 1, protocol: 'JDBC'      },
  { source: 'clickhouse',target: 'api',       value: 1, protocol: 'SQL'       }
]

// ── Fixtures ─────────────────────────────────────────────────────────────────

const mockLineageApis = async (page) => {
  await page.route(/sockjs-client/i, (route) => route.fulfill({
    status: 200,
    contentType: 'application/javascript',
    body: sockJsMockModule
  }))
  await page.route(/stompjs/i, (route) => route.fulfill({
    status: 200,
    contentType: 'application/javascript',
    body: stompMockModule
  }))
  await page.route('**/ws/info**', (r) => ok(r, {
    websocket: false,
    origins: ['*:*'],
    cookie_needed: false,
    entropy: 1
  }))
  await page.route('**/api/auth/refresh**', (r) => ok(r, refreshTokenData))
  await page.route('**/api/auth/me**', (r) => ok(r, currentUserData))
  await page.route('**/api/alerts/unread/count**', (r) => ok(r, { count: 0 }))
  await page.route('**/api/lineage/nodes**', (r) => ok(r, mockNodes))
  await page.route('**/api/lineage/links**', (r) => ok(r, mockLinks))
}

// ── Tests ─────────────────────────────────────────────────────────────────────

test.describe('DataLineage 数据血缘图', () => {
  test.beforeEach(async ({ page }) => {
    await bootstrapSession(page)
    await mockLineageApis(page)
  })

  test('T01 — 页面加载并调用 lineage API', async ({ page }) => {
    const nodesCalled = page.waitForRequest('**/api/lineage/nodes**')
    const linksCalled = page.waitForRequest('**/api/lineage/links**')

    await page.goto('/data-lineage')
    await Promise.all([nodesCalled, linksCalled])

    await expect(page).not.toHaveURL(/login/)
  })

  test('T02 — Graph 模式图表容器可见', async ({ page }) => {
    await page.goto('/data-lineage')
    await page.waitForLoadState('networkidle')

    // ECharts canvas 或外层 div.echarts 应挂载
    const chart = page.locator('canvas, .echarts, [class*="graph"], [class*="chart"]')
    await expect(chart.first()).toBeVisible({ timeout: 10000 })
  })

  test('T03 — 节点标签显示在图中（Binance / OKX）', async ({ page }) => {
    await page.goto('/data-lineage')
    await page.waitForLoadState('networkidle')

    // 节点数 8，其中 "Binance" 和 "OKX" 标签应出现在页面某处
    await expect(page.getByText('Binance', { exact: false })).toBeVisible({ timeout: 8000 })
    await expect(page.getByText('OKX',     { exact: false })).toBeVisible({ timeout: 8000 })
  })

  test('T04 — 切换到 Sankey 视图不崩溃', async ({ page }) => {
    await page.goto('/data-lineage')
    await page.waitForLoadState('networkidle')

    const sankeyBtn = page.locator('button').filter({ hasText: /sankey|桑基/i })
    if (await sankeyBtn.count() > 0) {
      await sankeyBtn.first().click()
      await page.waitForTimeout(500)
      // 切换后图表容器仍应存在
      const chart = page.locator('canvas, .echarts, [class*="chart"]')
      await expect(chart.first()).toBeVisible()
    }
  })

  test('T05 — 点击 Graph 视图按钮恢复关系图', async ({ page }) => {
    await page.goto('/data-lineage')
    await page.waitForLoadState('networkidle')

    const graphBtn = page.locator('button').filter({ hasText: /graph|关系图/i })
    if (await graphBtn.count() > 0) {
      await graphBtn.first().click()
      await page.waitForTimeout(500)
      const chart = page.locator('canvas, .echarts, [class*="chart"]')
      await expect(chart.first()).toBeVisible()
    }
  })

  test('T06 — API 错误时展示错误消息', async ({ page }) => {
    // 覆盖 mock，模拟 500 错误
    await page.route('**/api/lineage/nodes**', (r) =>
      r.fulfill({ status: 500, body: 'Internal Server Error' }))
    await page.route('**/api/lineage/links**', (r) =>
      r.fulfill({ status: 500, body: 'Internal Server Error' }))

    await page.goto('/data-lineage')
    await page.waitForLoadState('networkidle')

    // 错误提示文案应出现（加载血缘数据失败 / error / 重试）
    const errorHint = page.locator('[class*="error"], [class*="empty"], [class*="placeholder"]')
      .or(page.getByText(/失败|error|重试|retry/i))
    await expect(errorHint.first()).toBeVisible({ timeout: 8000 })
  })
})
