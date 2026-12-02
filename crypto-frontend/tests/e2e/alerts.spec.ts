import { AxeBuilder } from '@axe-core/playwright'
import { expect, type Page } from '@playwright/test'
import { CEP_MATCH_ALERT } from '../support/fixtures/cep'

import { test } from './fixtures'
import { gotoWithTheme, setStoredTheme } from './theme'
import { fulfillWith, serveAlerts, serveWorkspaceShell } from './samples'

const axe = (page: Page) => new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()

async function serve(page: Page): Promise<{ lists: string[]; events: unknown[] }> {
  await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
  await serveWorkspaceShell(page)
  return serveAlerts(page)
}

test.describe('alerts', () => {
  for (const theme of ['dark', 'light'] as const) {
    test(`keeps optional history evidence honest in ${theme} mode`, async ({ page }, testInfo) => {
      await serve(page)
      let status = 'UNAVAILABLE'
      await page.route('**/api/alerts/15', (route) =>
        route.fulfill({
          json: {
            code: 200,
            data: {
              ...CEP_MATCH_ALERT,
              metadata: {
                ...CEP_MATCH_ALERT.metadata,
                brief: {
                  summary: '项目证据已返回，历史统计单独核验。',
                  isAdvisoryOnly: true,
                  historicalHitRateStatus: status,
                  historicalHitRate: status === 'AVAILABLE' ? { sampleCount: 2, winRate: 0, avgReturn30m: 0 } : null,
                },
              },
            },
          },
        }),
      )
      await page.setViewportSize({ width: 1440, height: 900 })
      async function verifyHistory(nextStatus: string, text: string): Promise<void> {
        status = nextStatus
        await gotoWithTheme(page, '/alerts?alert=15', theme)
        const brief = page.getByRole('region', { name: '自动简报' })
        await expect(brief).toContainText('项目证据已返回，历史统计单独核验。')
        await expect(brief).toContainText(text)
        if (status === 'AVAILABLE') {
          await expect(brief).toContainText('30 分钟方向对齐收益0.00%')
        } else {
          await expect(brief).not.toContainText('0.0%')
        }
        if (status === 'AVAILABLE' || status === 'UNAVAILABLE') {
          await brief.scrollIntoViewIfNeeded()
          await testInfo.attach(`brief-history-${status}-${theme}`, {
            body: await page.screenshot({ fullPage: true, animations: 'disabled' }),
            contentType: 'image/png',
          })
        }
      }
      await verifyHistory('UNAVAILABLE', '简报生成时，历史统计读取失败或数据不合格。')
      await verifyHistory('EMPTY', '简报生成时，尚无同方向已回标样本。')
      await verifyHistory('NOT_APPLICABLE', '未识别到方向信号，不计算历史命中率。')
      await verifyHistory('AVAILABLE', '历史命中率0.0%')
      status = 'UNAVAILABLE'
      await page.setViewportSize({ width: 390, height: 900 })
      await gotoWithTheme(page, '/alerts?alert=15', theme)
      const brief = page.getByRole('region', { name: '自动简报' })
      await expect(brief).toContainText('简报生成时，历史统计读取失败或数据不合格。')
      await brief.scrollIntoViewIfNeeded()
      expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
      await testInfo.attach(`brief-history-unavailable-mobile-${theme}`, {
        body: await page.screenshot({ fullPage: true, animations: 'disabled' }),
        contentType: 'image/png',
      })
      expect((await axe(page)).violations).toEqual([])
    })
  }

  test('shows each CEP condition and its own window without a last-bar substitute', async ({ page }, testInfo) => {
    const errors: string[] = []
    page.on('pageerror', (error) => errors.push(error.message))
    const calls = await serve(page)
    await page.route('**/api/alerts?*', (route) => {
      const search = new URL(route.request().url()).searchParams
      const records = [CEP_MATCH_ALERT].filter((record) =>
        Object.entries({
          lifecycleStatus: record.lifecycleStatus,
          severity: record.severity,
          alertType: record.alertType,
        }).every(([key, value]) => !search.has(key) || search.get(key) === value),
      )
      if (search.get('size') !== '1') calls.lists.push(search.toString())
      return route.fulfill({
        json: {
          code: 200,
          data: {
            current: 1,
            size: Number(search.get('size') ?? '20'),
            total: records.length,
            pages: records.length,
            records,
            hasPrevious: false,
            hasNext: false,
          },
        },
      })
    })
    await page.route('**/api/alerts/15', (route) => route.fulfill({ json: { code: 200, data: CEP_MATCH_ALERT } }))
    await page.goto('/alerts?alert=15')
    await expect(page.getByRole('heading', { name: '预警管理', level: 1 })).toBeVisible()
    const detail = page.getByRole('region', { name: '类型明细' })
    await expect(detail).toContainText('累计涨幅')
    await expect(detail).toContainText('(200 ÷ 100)%；阈值 > 1%；观察 5 分钟')
    await expect(detail).toContainText('(2000 ÷ 1000) 倍；阈值 ≥ 2 倍；观察 5 分钟')
    await expect(detail).not.toContainText('0.3937')
    await page.getByRole('combobox', { name: '类型' }).selectOption('CEP_RULE_MATCH')
    await expect.poll(() => calls.lists.at(-1)).toContain('alertType=CEP_RULE_MATCH')
    async function capture(width: number, theme: 'dark' | 'light'): Promise<void> {
      await page.setViewportSize({ width, height: 900 })
      await setStoredTheme(page, theme)
      await detail.scrollIntoViewIfNeeded()
      expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
      expect(await detail.evaluate((element) => element.scrollWidth - element.clientWidth)).toBeLessThanOrEqual(0)
      await testInfo.attach(`cep-match-${theme}-${width}`, {
        body: await page.screenshot({ fullPage: true, animations: 'disabled' }),
        contentType: 'image/png',
      })
    }
    await capture(1440, 'dark')
    await capture(1440, 'light')
    await capture(390, 'dark')
    await capture(390, 'light')
    expect((await axe(page)).violations).toEqual([])
    expect(errors).toEqual([])
  })
  test('keeps its conditions in the address, so a reload shows the same list', async ({ page }) => {
    const calls = await serve(page)
    await page.goto('/alerts')
    await expect(page.getByRole('heading', { name: '预警管理', level: 1 })).toBeVisible()
    const table = page.getByRole('table', { name: '预警列表' })
    await expect(table.getByRole('row')).toHaveCount(4)

    await page.getByRole('combobox', { name: '严重度' }).selectOption({ label: '高' })
    await expect(page).toHaveURL(/severity=high/)
    await page.reload()

    await expect(page.getByRole('combobox', { name: '严重度' })).toHaveValue('high')
    await expect(page.getByRole('button', { name: '清除条件：严重度 高' })).toBeVisible()
    expect(calls.lists.at(-1)).toContain('severity=HIGH')
  })

  test('opens an alert’s detail in the dock beside the list, with its brief', async ({ page }) => {
    await serve(page)
    await page.goto('/alerts?alert=15')

    const dock = page.getByRole('complementary', { name: '证据坞' })
    await expect(dock.getByRole('button', { name: '预警详情' })).toHaveAttribute('aria-pressed', 'true')
    await expect(dock.getByRole('region', { name: '自动简报' })).toContainText('历史命中率61.0%')
    await expect(page.getByRole('table', { name: '预警列表' })).toBeVisible()

    await dock.getByRole('button', { name: '关闭详情' }).click()
    await expect(page).not.toHaveURL(/alert=15/)
  })

  for (const theme of ['dark', 'light'] as const) {
    test(`shows the Why report in the dock, recording the view, and meets WCAG 2.1 AA in the ${theme} theme`, async ({
      page,
    }) => {
      const calls = await serve(page)
      await gotoWithTheme(page, '/alerts?alert=15&view=why', theme)

      const report = page.getByRole('article', { name: '预警 alert-1792491908099-27847aba 的追因报告' })
      await expect(report.getByRole('region', { name: '结论' })).toContainText('主要由现货买盘推动')
      await expect(report.getByRole('region', { name: '证据' })).toContainText('证据收集：1 路不可用或状态未知')
      await expect.poll(() => calls.events.length).toBeGreaterThan(0)
      expect((await axe(page)).violations).toEqual([])

      await report.getByRole('button', { name: '证据业务时间' }).click()
      await expect(report.getByRole('region', { name: '证据业务时间' })).toBeVisible()
      expect((await axe(page)).violations).toEqual([])
    })
  }

  for (const theme of ['dark', 'light'] as const) {
    test(`meets WCAG 2.1 AA with the list, the detail and the routing tab in the ${theme} theme`, async ({ page }) => {
      await serve(page)
      await gotoWithTheme(page, '/alerts?alert=15', theme)
      await expect(page.getByRole('region', { name: '自动简报' })).toBeVisible()
      expect((await axe(page)).violations).toEqual([])

      await page.getByRole('tab', { name: '通知路由' }).click()
      await expect(page.getByText('最近投递成功')).toBeVisible()
      expect((await axe(page)).violations).toEqual([])
    })
  }

  for (const theme of ['dark', 'light'] as const) {
    test(`shows complete case identities on a phone without overflow in ${theme} mode [C-C7-85→M58]`, async ({
      page,
    }, testInfo) => {
      const caseId = 'a'.repeat(64)
      const unknownId = 'b'.repeat(64)
      await page.setViewportSize({ width: 390, height: 844 })
      await serve(page)
      await page.route('**/api/cognition/why/*', (route) =>
        route.fulfill({
          status: 200,
          json: {
            code: 200,
            source: 'SIDECAR',
            data: {
              summary: `参考历史案例[${caseId}]，另一个引用暂不可用[${unknownId}]。`,
              drivers: [{ claim: '历史形态供核对', evidence_ids: [caseId] }],
              analogies: [{ case_id: caseId, similarity: 0.23, post_outcome_pct: 0, outcome_status: 'MATURED' }],
              nodes: [
                {
                  graphId: 'graph-phone-case',
                  nodeId: caseId,
                  nodeType: 'CASE_HISTORY',
                  provenance: 'DERIVED',
                  payload: JSON.stringify({
                    case_id: caseId,
                    symbol: 'SOL-USDT',
                    trigger_time: '2026-10-01T03:35:00Z',
                    status: 'COMPLETED',
                    post_return_30m: 0,
                    similarity: 0.23,
                  }),
                },
              ],
              collection_status: { CASE_HISTORY: 'RETURNED' },
            },
          },
        }),
      )
      await gotoWithTheme(page, '/alerts?alert=15&view=why', theme)

      const report = page.getByRole('article', { name: '预警 alert-1792491908099-27847aba 的追因报告' })
      await expect(report.getByRole('region', { name: '证据', exact: true })).toBeVisible()
      await expect(report.getByRole('region', { name: '相似案例' }).getByText(caseId, { exact: true })).toBeVisible()
      await report.getByRole('button', { name: `[${caseId}]`, exact: true }).click()
      expect(await report.evaluate((element) => element.scrollWidth - element.clientWidth)).toBeLessThanOrEqual(0)
      expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
      await page.screenshot({ path: testInfo.outputPath('why-case-report-phone.png'), fullPage: true })

      await report.getByRole('button', { name: '证据业务时间', exact: true }).click()
      await expect(
        report.getByRole('region', { name: '证据业务时间' }).getByText(caseId, { exact: true }),
      ).toBeVisible()
      expect(await report.evaluate((element) => element.scrollWidth - element.clientWidth)).toBeLessThanOrEqual(0)
      expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
      await page.screenshot({ path: testInfo.outputPath('why-case-timeline-phone.png'), fullPage: true })
    })
  }

  test('fits a phone without scrolling sideways, listing the alerts as cards', async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    await serve(page)
    await page.goto('/alerts')

    await expect(page.getByRole('list', { name: '预警列表' }).getByRole('listitem')).toHaveCount(3)
    expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
    expect((await axe(page)).violations).toEqual([])
  })
})
