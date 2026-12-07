import { AxeBuilder } from '@axe-core/playwright'
import { expect } from '@playwright/test'

import { test } from './fixtures'
import { gotoWithTheme } from './theme'
import { fulfillWith, serveDashboard, serveWorkspaceShell } from './samples'

test.describe('dashboard [B-D7-18]', () => {
  test('opens straight from the address, answering first and showing the live reading', async ({ page }) => {
    await page.setViewportSize({ width: 1552, height: 835 })
    await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
    await serveWorkspaceShell(page)
    await serveDashboard(page)
    await page.goto('/dashboard')

    await expect(page).toHaveURL(/\/dashboard$/)
    await expect(page.getByRole('heading', { name: '有问题需要立即处理', level: 2 })).toBeVisible()
    const bitcoin = page.getByRole('article', { name: 'BTC 融合行情' })
    await expect(bitcoin.getByText('67,412.50')).toBeVisible()
    const pipeline = page.getByRole('region', { name: '数据管道' })
    await expect(pipeline.getByText('作业 7 / 7')).toBeVisible()
    await expect(pipeline.getByText('1m K 线输出 4.2 条/秒')).toBeVisible()
    await expect(pipeline.getByRole('listitem').filter({ hasText: 'Kafka' }).locator('line')).toHaveAttribute(
      'stroke-dasharray',
      '4 6',
    )
    const scope = page.getByTitle('ClickHouse 写入观测范围')
    await scope.focus()
    await page.keyboard.press('Enter')
    await expect(page.getByText('速率与最近写入仅观测下列表，不是全库写入吞吐。')).toBeVisible()
    await expect(page.getByText('ads_dq_event_quarantine', { exact: true })).toBeVisible()
    await page.keyboard.press('Enter')
    await expect(page.getByText('ads_dq_event_quarantine', { exact: true })).toBeHidden()
    const alerts = pipeline.getByRole('listitem').filter({ hasText: '交易所 → 预警' })
    const total = alerts.getByText(/^共 .* 条$/)
    const latency = alerts.getByText('交易所 → 预警')
    const sampleScope = alerts.getByText(/只含应答的 API 实例最近 \d+ 条预警/)
    await expect(sampleScope).toBeHidden()
    const totalBox = await total.boundingBox()
    const latencyBox = await latency.boundingBox()
    if (totalBox === null || latencyBox === null) throw new TypeError('Alert readings are missing.')
    expect(latencyBox.y - (totalBox.y + totalBox.height)).toBeLessThan(12)
    const samples = alerts.getByLabel('样本：预警延迟采样范围')
    await samples.press('Enter')
    await expect(sampleScope).toBeVisible()
    await samples.press('Enter')
    await expect(sampleScope).toBeHidden()
    await pipeline.screenshot({ path: test.info().outputPath('pipeline-notebook.png') })
    await expect(page.getByRole('figure', { name: 'BTC 价格走势' })).toBeVisible()
  })

  for (const theme of ['dark', 'light'] as const) {
    test(`stays readable with a source down, meeting WCAG 2.1 AA in the ${theme} theme`, async ({ page }) => {
      await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
      await serveWorkspaceShell(page)
      await serveDashboard(page, { '**/api/monitor/dq/trend?*': 'monitor/unavailable' })
      await gotoWithTheme(page, '/dashboard', theme)
      await expect(page.getByRole('heading', { name: '运行总览', level: 1 })).toBeVisible()

      await expect(page.getByText(/质量趋势。其余数据照常显示/)).toBeVisible()
      await expect(page.getByRole('region', { name: '数据质量' }).getByText('质量分趋势暂不可用')).toBeVisible()
      await expect(page.getByRole('region', { name: '先处理' }).getByText('巨鲸交易', { exact: true })).toBeVisible()

      const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()
      expect(results.violations).toEqual([])
    })
  }
})
