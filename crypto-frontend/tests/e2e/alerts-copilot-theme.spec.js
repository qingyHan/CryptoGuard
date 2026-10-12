/**
 * 预警与 Copilot 暗色主题契约。
 *
 * 使用本地 mock 数据覆盖预警管理、Why 抽屉和独立智能研判工作台，
 * 不依赖真实通知通道、Sidecar 或 WebSocket。
 */
import { expect, test } from '@playwright/test'
import { readFileSync } from 'node:fs'
import { installBackendFreeBrowserMocks } from './support/backend-free-browser.js'
import { expectNoAccessibilityViolations } from './support/accessibility.js'
import { expectStableScreenshot } from './support/visual-regression.js'

const ok = (route, data) =>
  route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({ code: 200, message: 'Success', data })
  })

test('alerts and copilot use semantic dark surfaces without a second dark theme', async ({
  page
}, testInfo) => {
  const pageErrors = []
  page.on('pageerror', (error) => pageErrors.push(error.message))

  await page.addInitScript(() => {
    localStorage.setItem('crypto-guard-theme', 'dark')
    localStorage.setItem(
      'user_profile',
      JSON.stringify({ userId: 4003, username: 'alerts-e2e', roles: ['ROLE_USER'] })
    )
  })

  await page.route('**/*', async (route) => {
    const path = new URL(route.request().url()).pathname
    if (!path.startsWith('/api/')) {
      await route.continue()
      return
    }
    if (path.endsWith('/api/auth/me')) {
      return ok(route, { userId: 4003, username: 'alerts-e2e', roles: ['ROLE_USER'] })
    }
    if (path.endsWith('/api/auth/refresh')) {
      return ok(route, {
        accessToken: 'e2e-access-token',
        user: { userId: 4003, username: 'alerts-e2e', roles: ['ROLE_USER'] }
      })
    }
    if (path.endsWith('/api/user/symbols') || path.endsWith('/api/user/preferences/symbols')) {
      return ok(route, {
        selectedSymbols: ['BTC-USDT'],
        availableSymbols: [{ symbol: 'BTC-USDT', displayName: 'BTC/USDT' }],
        maxSelectable: 20
      })
    }
    if (path.endsWith('/api/alerts/notifications/overview')) {
      return ok(route, {
        subscriptions: [],
        channels: [],
        summary: { total: 0, delivered: 0, failed: 0 },
        deliveries: []
      })
    }
    if (path.endsWith('/api/alerts')) {
      return ok(route, {
        records: [
          {
            id: 1,
            alertId: 'alert-e2e-1',
            symbol: 'BTC-USDT',
            alertType: 'PRICE_SPIKE',
            severity: 'HIGH',
            lifecycleStatus: 'OPEN',
            currentPrice: 40150,
            changePercent: 2.5,
            triggerTime: Date.now(),
            isRead: false,
            message: '价格短时上涨'
          }
        ],
        total: 1
      })
    }
    if (path.endsWith('/api/cognition/why/1')) {
      return ok(route, {
        summary: '盘口深度证据 [depth-e2e-1] 支撑该异常。',
        drivers: [],
        counter_evidence: [],
        analogies: [],
        model: 'mock-why-engine',
        latencyMs: 18,
        correlationId: 'trace-e2e-1',
        nodes: [
          {
            nodeId: 'depth-e2e-1',
            nodeType: 'ORDERBOOK_SNAPSHOT',
            relevanceScore: 0.92,
            provenance: 'OBSERVED',
            createdAt: new Date().toISOString(),
            payload: { bids: [[40140, 2]], asks: [[40160, 1]] }
          }
        ]
      })
    }
    if (path.endsWith('/api/cognition/chat/stream') && route.request().method() === 'POST') {
      const body =
        'event: session\ndata: {"version":1,"sequence":1,"event":"session","payload":{"sessionId":"session-e2e-context"}}\n\n' +
        'event: final\ndata: {"version":1,"sequence":2,"event":"final","payload":{"sessionId":"session-e2e-context","answer":"已基于追因证据完成只读复核。","grounded":true,"evidenceCount":1,"steps":[]}}\n\n' +
        'event: done\ndata: {"version":1,"sequence":3,"event":"done","payload":{}}\n\n'
      return route.fulfill({ status: 200, contentType: 'text/event-stream', body })
    }
    if (path.endsWith('/api/cognition/chat') && route.request().method() === 'POST') {
      return ok(route, {
        sessionId: 'session-e2e-context',
        answer: '已基于追因证据完成只读复核。',
        grounded: true,
        evidenceCount: 1,
        steps: []
      })
    }
    if (path.endsWith('/api/cognition/chat/sessions')) return ok(route, [])
    if (path.endsWith('/api/alerts/unread/count')) return ok(route, 1)
    return ok(route, {})
  })
  await installBackendFreeBrowserMocks(page)

  await page.goto('/alerts')
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  await expect(page.getByRole('heading', { name: '预警管理' })).toBeVisible()
  await expect(page.locator('.filter-form')).toBeVisible({ timeout: 10_000 })

  const baseSurfaces = await page.evaluate(() => {
    const resolveToken = (token) => {
      const probe = document.createElement('span')
      probe.style.backgroundColor = `var(${token})`
      document.body.appendChild(probe)
      const value = getComputedStyle(probe).backgroundColor
      probe.remove()
      return value
    }
    return {
      filter: getComputedStyle(document.querySelector('.filter-form')).backgroundColor,
      routeMetric: getComputedStyle(document.querySelector('.route-metric')).backgroundColor,
      expectedHover: resolveToken('--color-bg-hover')
    }
  })
  expect(baseSurfaces.filter).toBe(baseSurfaces.expectedHover)
  expect(baseSurfaces.routeMetric).toBe(baseSurfaces.expectedHover)
  const statsGeometry = await page.evaluate(() => {
    const status = document.querySelector('.alert-stats-bar > .stat-item').getBoundingClientRect()
    const firstMetric = document.querySelector('.metrics-grid .metric-item').getBoundingClientRect()
    return { statusRight: status.right, firstMetricLeft: firstMetric.left }
  })
  expect(statsGeometry.statusRight).toBeLessThanOrEqual(statsGeometry.firstMetricLeft)
  await expectNoAccessibilityViolations(page, expect)
  await expectStableScreenshot(page, expect, 'alerts-dark.png')

  await page.getByRole('button', { name: '智能研判' }).click()
  await expect(page).toHaveURL(/\/copilot\?context=GENERAL/)
  await expect(page.locator('.collaboration-container')).toBeVisible()
  await expect(page.locator('.welcome-box')).toBeVisible()
  await page.waitForTimeout(350)

  const copilotSurfaces = await page.evaluate(() => {
    const resolveToken = (token) => {
      const probe = document.createElement('span')
      probe.style.backgroundColor = `var(${token})`
      document.body.appendChild(probe)
      const value = getComputedStyle(probe).backgroundColor
      probe.remove()
      return value
    }
    return {
      container: getComputedStyle(document.querySelector('.collaboration-container'))
        .backgroundColor,
      welcome: getComputedStyle(document.querySelector('.welcome-box')).backgroundColor,
      expectedPage: resolveToken('--color-bg-page'),
      expectedCard: resolveToken('--color-bg-card')
    }
  })
  expect(copilotSurfaces.container).toBe(copilotSurfaces.expectedPage)
  expect(copilotSurfaces.welcome).toBe(copilotSurfaces.expectedCard)

  const viewportGeometry = await page.evaluate(() => {
    const workspace = document.querySelector('.copilot-conversation').getBoundingClientRect()
    const composer = document.querySelector('.chat-input-area').getBoundingClientRect()
    return {
      viewportHeight: window.innerHeight,
      workspaceTop: workspace.top,
      workspaceBottom: workspace.bottom,
      composerBottom: composer.bottom,
      pageScrollHeight: document.documentElement.scrollHeight
    }
  })
  expect(viewportGeometry.workspaceTop).toBeGreaterThanOrEqual(0)
  expect(viewportGeometry.workspaceBottom).toBeLessThanOrEqual(viewportGeometry.viewportHeight + 1)
  expect(viewportGeometry.composerBottom).toBeLessThanOrEqual(viewportGeometry.viewportHeight + 1)
  expect(viewportGeometry.pageScrollHeight).toBeLessThanOrEqual(viewportGeometry.viewportHeight + 1)
  await expectNoAccessibilityViolations(page, expect)
  await expectStableScreenshot(page, expect, 'copilot-general-dark.png')

  await page.goto('/alerts')
  await page.getByRole('button', { name: '智能追因' }).click()
  await expect(page.locator('.continuation-panel')).toBeVisible()
  await expect(page.getByText('继续验证这条推理链')).toBeVisible()
  const whyDrawerGeometry = await page.evaluate(() => {
    const overlay = document.querySelector('.copilot-drawer-overlay')
    const rect = overlay.getBoundingClientRect()
    return {
      parentIsBody: overlay.parentElement === document.body,
      top: rect.top,
      bottom: rect.bottom,
      viewportHeight: window.innerHeight
    }
  })
  expect(whyDrawerGeometry.parentIsBody).toBe(true)
  expect(whyDrawerGeometry.top).toBe(0)
  expect(whyDrawerGeometry.bottom).toBe(whyDrawerGeometry.viewportHeight)
  await expectNoAccessibilityViolations(page, expect)
  await expectStableScreenshot(page, expect, 'why-drawer-dark.png')

  await page.getByRole('button', { name: '携带证据继续对话' }).click()
  await expect(page).toHaveURL(/\/copilot\?context=ALERT/)
  await expect(page.locator('.chat-context-banner')).toContainText(
    '来自智能追因 · BTC-USDT · Trace trace-e2e-1'
  )
  await expect(page.locator('.chat-context-banner')).toContainText('告警 alert-e2e-1')
  await expect(page.getByText('已基于追因证据完成只读复核。')).toBeVisible()
  const traceButton = page.getByRole('button', { name: '复制完整 Trace ID' })
  await expect(traceButton).toBeVisible()
  await expect(traceButton).toHaveAttribute('title', /session-e2e-context/)
  await expectNoAccessibilityViolations(page, expect)
  await expectStableScreenshot(page, expect, 'copilot-alert-context-dark.png')

  expect(pageErrors).toEqual([])
  await page.screenshot({ path: testInfo.outputPath('alerts-copilot-dark.png'), fullPage: true })

  // 复用 Java 序列化合同；长版本值也必须可读，不能撑破证据卡。
  const prediction = JSON.parse(
    readFileSync(
      new URL(
        '../../../crypto-api-service/src/test/resources/contracts/model-prediction.json',
        import.meta.url
      ),
      'utf8'
    )
  )
  await page.route('**/api/cognition/why/1', (route) =>
    ok(route, {
      summary: '模型记录只表示派生信号，不代表预测胜率。',
      drivers: [],
      counter_evidence: [],
      analogies: [],
      nodes: [
        {
          nodeId: 'model-contract',
          nodeType: 'MODEL_PREDICTION',
          relevanceScore: 0.8,
          provenance: 'DERIVED',
          payload: { ...prediction, model_version: 'artifact-' + 'a'.repeat(64) }
        }
      ]
    })
  )
  // 提高截图视口，避免把超过滚动区高度的整张卡截成局部片段。
  await page.setViewportSize({ width: 1280, height: 1100 })
  await page.goto('/alerts')
  await page.getByRole('button', { name: '智能追因' }).click()
  const predictionCard = page.locator('#evidence-card-model-contract')
  await expect(predictionCard).toContainText(prediction.model_name)
  await expect(predictionCard).toContainText('观望 (HOLD)')
  await expect(predictionCard).toContainText('0.000000')
  await expect(predictionCard).toContainText('分数语义未声明，不解释为概率')
  await expect(predictionCard).not.toContainText('50%')
  await expect(predictionCard).not.toContainText('预期空间')
  await predictionCard.scrollIntoViewIfNeeded()
  await expect(predictionCard.getByRole('status')).toBeInViewport()
  await predictionCard.screenshot({ path: testInfo.outputPath('model-evidence-dark.png') })
  await page.setViewportSize({ width: 640, height: 900 })
  await expect
    .poll(() => predictionCard.evaluate((node) => node.scrollWidth - node.clientWidth))
    .toBeLessThanOrEqual(2)
  await predictionCard.getByRole('status').scrollIntoViewIfNeeded()
  await expect(predictionCard.getByRole('status')).toBeInViewport()
  await expectNoAccessibilityViolations(page, expect)
  await page.getByRole('tab', { name: '时序归因流' }).click()
  await expect(page.locator('.timeline-desc')).toContainText('观望 (HOLD)；记录分数 0.000000')
  expect(pageErrors).toEqual([])
})
