import { AxeBuilder } from '@axe-core/playwright'
import { expect, type Page, type Route } from '@playwright/test'

import { publish, serveBroker } from './broker'
import { test } from './fixtures'
import { gotoWithTheme } from './theme'
import { fulfillWith, serveWorkspaceShell } from './samples'
import { sample, type SampleName } from '../support/fixtures/samples'
import { measureSnapshot } from '../support/fixtures/dq-control'

const axe = (page: Page) => new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()

type Answer = (route: Route) => Promise<void>

const refused = (route: Route): Promise<void> =>
  route.fulfill({
    status: 403,
    contentType: 'application/json',
    body: JSON.stringify({ code: 403, message: 'Access Denied', success: false }),
  })

const offline = (route: Route): Promise<void> => route.abort('internetdisconnected')

/** Synthetic partial-evidence plan: the original suppression and the later global reduction keep separate leases. */
function withMeasures(issuedAt: number): Answer {
  const plan = measureSnapshot(
    [
      {
        kind: 'SUPPRESS_SYMBOLS',
        exchange: 'BINANCE',
        suppressedSymbols: ['BTC-USDT'],
        issuedAt,
        expireAt: issuedAt + 300_000,
      },
      {
        kind: 'REDUCE_LOAD',
        exchange: '',
        suppressedSymbols: [],
        issuedAt: issuedAt + 120_000,
        expireAt: issuedAt + 420_000,
      },
    ],
    { evidence: { pressure: 'ACTIVE', targets: 'UNAVAILABLE', exchange: 'BINANCE' } },
  )
  return (route) => {
    const { body } = sample('dq/quarantine.ok')
    if (
      typeof body !== 'object' ||
      body === null ||
      !('data' in body) ||
      typeof body.data !== 'object' ||
      body.data === null
    )
      throw new TypeError('DQ workbench sample has no data.')
    return route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ ...body, data: { ...body.data, remediation: plan } }),
    })
  }
}

/** The workspace, the workbench reads (answered by `workbench`, switchable) and a broker recording the DQ topics. */
async function serveDqPage(
  page: Page,
  options: { role?: 'ops' | 'user'; workbench?: SampleName; suspects?: SampleName } = {},
) {
  const answers: Record<'workbench' | 'autonomy' | 'suspects', Answer> = {
    workbench: (route) => fulfillWith(route, options.workbench ?? 'dq/quarantine.ok'),
    autonomy: (route) => fulfillWith(route, 'dq/autonomy.captured'),
    suspects: (route) => fulfillWith(route, options.suspects ?? 'dq/suspect.ok'),
  }
  const writes: string[] = []
  await page.route('**/api/auth/refresh', (route) =>
    fulfillWith(route, options.role === 'ops' ? 'auth/refresh.ops' : 'auth/refresh.ok'),
  )
  await serveWorkspaceShell(page)
  const broker = await serveBroker(page, (destination) => destination.startsWith('/topic/dq-quarantine'))
  await page.route('**/api/analysis/dq/quarantine?*', (route) => answers.workbench(route))
  await page.route('**/api/monitor/dq/autonomy', (route) => answers.autonomy(route))
  await page.route('**/api/monitor/dq/suspect?*', (route) => answers.suspects(route))
  await page.route('**/api/monitor/dq/remediation/**', async (route) => {
    writes.push(route.request().url())
    await fulfillWith(route, 'dq/override.ok')
  })
  return { answers, writes, broker }
}

test.describe('quality quarantine', () => {
  test('subscribes to the DQ topics and puts a pushed row on top and a pushed incident into the answer', async ({
    page,
  }) => {
    const { broker } = await serveDqPage(page, { role: 'ops' })
    await page.goto('/dq-quarantine')
    const table = page.getByRole('table', { name: '隔离明细' })
    await expect(table.getByRole('row')).toHaveCount(4)
    await expect.poll(() => broker.subscriptions.has('/topic/dq-quarantine')).toBe(true)
    await expect.poll(() => broker.subscriptions.has('/topic/dq-quarantine/incident')).toBe(true)
    await expect(page.getByText('已连接并订阅 DQ 推送，每 60 秒核对一次汇总')).toBeVisible()

    publish(
      broker,
      '/topic/dq-quarantine',
      {
        stdSymbol: 'XRP-USDT',
        sourceExchange: 'okx',
        reasonCode: 'SEQ_GAP',
        dqScore: 0.3,
        latencyMs: 120,
        quarantinedAt: Date.parse('2026-10-27T08:30:00Z'),
      },
      'push-1',
    )
    await expect(table.getByRole('row')).toHaveCount(5)
    await expect(table.getByRole('row').nth(1)).toContainText('XRP-USDT')
    await expect(table.getByRole('row').nth(1)).toContainText('序列缺口')

    publish(
      broker,
      '/topic/dq-quarantine/incident',
      { status: 'ALERT', statusReason: 'quarantineBurst=21/20' },
      'push-2',
    )
    await expect(page.getByRole('region', { name: '处置状态' })).toContainText('告警')
  })

  test('hides the summary, the rows and the conditions while refused, and shows them again once allowed [E-Q7-53]', async ({
    page,
  }) => {
    const { answers } = await serveDqPage(page, { role: 'ops' })
    answers.workbench = refused
    await page.goto('/dq-quarantine')
    await expect(page.getByText('当前账号无权查看质量隔离数据')).toBeVisible()
    await expect(page.getByRole('region', { name: '处置状态' })).toHaveCount(0)
    await expect(page.getByRole('table', { name: '隔离明细' })).toHaveCount(0)
    await expect(page.getByRole('region', { name: '筛选条件' })).toHaveCount(0)
    await expect(page.getByRole('button', { name: '人工接管' })).toHaveCount(0)

    answers.workbench = (route) => fulfillWith(route, 'dq/quarantine.ok')
    await page.getByRole('button', { name: '重新检查权限' }).click()
    await expect(page.getByRole('table', { name: '隔离明细' }).getByRole('row')).toHaveCount(4)
    await expect(page.getByRole('region', { name: '处置状态' })).toBeVisible()
    await expect(page.getByRole('region', { name: '筛选条件' })).toBeVisible()
  })

  test('keeps the last snapshot when the network drops, and says which parts are old [E-Q7-54]', async ({ page }) => {
    const { answers } = await serveDqPage(page, { workbench: 'dq/quarantine.captured' })
    await page.goto('/dq-quarantine?tab=suspects')
    await expect(page.getByRole('list', { name: '可疑来源' })).toBeVisible()
    answers.workbench = offline
    answers.suspects = offline
    await page.getByRole('button', { name: '刷新' }).click()
    await expect(page.getByText(/实时事件不代表汇总已更新/)).toBeVisible()
    await expect(page.getByText(/可疑数据刷新失败，保留上次快照/)).toBeVisible()
    await expect(page.getByRole('region', { name: '处置状态' })).toBeVisible()
    await expect(page.getByRole('list', { name: '可疑来源' })).toBeVisible()
  })

  for (const theme of ['dark', 'light'] as const) {
    test(`meets WCAG 2.1 AA with rows, a row opened and the takeover dialog in the ${theme} theme`, async ({
      page,
    }) => {
      const { answers } = await serveDqPage(page, { role: 'ops' })
      answers.workbench = withMeasures(Date.now() - 120_000)
      await gotoWithTheme(page, '/dq-quarantine', theme)
      const measures = page.getByRole('list', { name: '逐项处置期限' })
      await expect(measures.getByRole('listitem')).toHaveCount(2)
      await expect(measures).toContainText('Binance · 抑制交易对 BTC-USDT')
      await expect(measures).toContainText('各交易所 · 全局降载')
      await page.getByRole('button', { name: '查看 BTC-USDT 的隔离详情' }).click()
      await expect(page.getByRole('region', { name: '隔离详情' })).toBeVisible()
      expect((await axe(page)).violations).toEqual([])
      await test
        .info()
        .attach(`dq-v2-${theme}`, { body: await page.screenshot({ fullPage: true }), contentType: 'image/png' })
      await page.getByRole('tab', { name: /处置时间线/ }).click()
      await expect(page.getByRole('list', { name: '处置时间线' })).toBeVisible()
      expect((await axe(page)).violations).toEqual([])
      await page.getByRole('button', { name: '人工接管' }).click()
      await expect(page.getByRole('dialog', { name: '人工接管' })).toBeVisible()
      expect((await axe(page)).violations).toEqual([])
    })
  }

  test('fits a phone without scrolling sideways, the operator’s actions before the rows', async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    const { writes, answers } = await serveDqPage(page, { role: 'ops' })
    answers.workbench = withMeasures(Date.now() - 120_000)
    await page.goto('/dq-quarantine')
    await expect(page.getByRole('table', { name: '隔离明细' }).getByRole('row')).toHaveCount(4)
    await expect(page.getByRole('list', { name: '逐项处置期限' }).getByRole('listitem')).toHaveCount(2)
    expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
    const actions = await page.getByRole('button', { name: '人工接管' }).boundingBox()
    const rows = await page.getByRole('table', { name: '隔离明细' }).boundingBox()
    expect(actions?.y ?? Number.POSITIVE_INFINITY).toBeLessThan(rows?.y ?? 0)
    expect((await axe(page)).violations).toEqual([])
    expect(writes).toEqual([])
    await test
      .info()
      .attach('dq-v2-phone', { body: await page.screenshot({ fullPage: true }), contentType: 'image/png' })
  })
})
