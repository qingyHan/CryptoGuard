import { expect, type Page } from '@playwright/test'

import { test } from '../e2e/fixtures'
import {
  fulfillWith,
  serveArbitrage,
  serveBacktest,
  serveDashboard,
  serveMarketBackdrop,
  serveWorkspaceShell,
} from '../e2e/samples'

/** The moment every page is looked at: just after the captured samples were taken. */
const NOW = new Date('2026-10-18T02:06:30Z')

type Theme = 'light' | 'dark'

async function prepare(page: Page, theme: Theme, sidebar?: { folded: boolean }): Promise<void> {
  await page.clock.setFixedTime(NOW)
  await page.addInitScript(
    ({ theme: chosen, folded }) => {
      localStorage.setItem(
        'cg.appearance',
        JSON.stringify({ theme: chosen, direction: 'green-up', density: 'comfortable' }),
      )
      if (folded !== undefined) localStorage.setItem('cg.sidebar', JSON.stringify({ folded, width: 240 }))
    },
    { theme, folded: sidebar?.folded },
  )
}

async function signedIn(page: Page): Promise<void> {
  await page.route('**/api/auth/refresh', (route) => fulfillWith(route, 'auth/refresh.ok'))
  await page.route('**/api/auth/me', (route) => fulfillWith(route, 'auth/me.ok'))
  await serveWorkspaceShell(page)
}

for (const theme of ['light', 'dark'] as const) {
  test(`sign-in page, ${theme}`, async ({ page }) => {
    await prepare(page, theme)
    await serveMarketBackdrop(page)
    await page.goto('/login?redirect=%2Fdashboard')
    await expect(page.getByRole('dialog', { name: '登录' })).toBeVisible()
    await expect(page.getByText('BTC').first()).toBeVisible()
    await expect(page).toHaveScreenshot(`login-${theme}.png`)
  })

  test(`design walkthrough, ${theme}`, async ({ page }) => {
    await prepare(page, theme)
    await signedIn(page)
    await page.goto('/design')
    await expect(page.getByRole('heading', { name: '设计走查', level: 1 })).toBeVisible()
    await expect(page).toHaveScreenshot(`design-${theme}.png`, { fullPage: true })
  })

  test(`overview with the sidebar open, ${theme}`, async ({ page }) => {
    await prepare(page, theme, { folded: false })
    await signedIn(page)
    await serveDashboard(page)
    await page.goto('/dashboard')
    await expect(page.getByRole('heading', { name: '运行总览', level: 1 })).toBeVisible()
    await expect(page.getByRole('region', { name: '脉搏条' }).getByText('12', { exact: true })).toBeVisible()
    await expect(page).toHaveScreenshot(`dashboard-${theme}.png`)
  })
}

test('arbitrage with the sidebar folded to its rail', async ({ page }) => {
  await prepare(page, 'light', { folded: true })
  await signedIn(page)
  await serveArbitrage(page)
  await page.goto('/arbitrage')
  await expect(page.getByRole('table', { name: '套利机会' }).getByRole('row')).toHaveCount(5)
  await expect(page).toHaveScreenshot('arbitrage-folded-light.png')
})

test('a backtest result', async ({ page }) => {
  await prepare(page, 'light', { folded: false })
  await signedIn(page)
  await serveBacktest(page)
  await page.goto('/backtest?run=ec38359978774842b42aed75f317fb72')
  await expect(page.getByRole('heading', { name: '回测结果统计' })).toBeVisible()
  await expect(page.getByRole('table', { name: '成交记录' }).getByRole('row')).toHaveCount(9)
  await expect(page).toHaveScreenshot('backtest-light.png', { fullPage: true })
})

test('a phone: the overview and the navigation drawer', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await prepare(page, 'light')
  await signedIn(page)
  await serveDashboard(page)
  await page.goto('/dashboard')
  await expect(page.getByRole('heading', { name: '运行总览', level: 1 })).toBeVisible()
  await expect(page).toHaveScreenshot('dashboard-phone.png')
  await page.getByRole('button', { name: '打开导航' }).click()
  await expect(page.getByRole('dialog', { name: '导航' })).toBeVisible()
  await expect(page).toHaveScreenshot('drawer-phone.png')
})
