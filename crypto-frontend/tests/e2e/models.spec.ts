import { AxeBuilder } from '@axe-core/playwright'
import { expect, type Page } from '@playwright/test'

import { analysisCapture, envelopeOf } from '../support/fixtures/analysis.ts'
import { test } from './fixtures'
import { fulfillWith, serveWorkspaceShell } from './samples'

const axe = (page: Page) => new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa']).analyze()

const json = (data: unknown): { contentType: string; body: string } => ({
  contentType: 'application/json',
  body: JSON.stringify(envelopeOf(data)),
})

/** The captured governance, with a candidate waiting for approval; records page errors. */
async function serveModels(page: Page, role: 'user' | 'ops'): Promise<{ errors: Error[] }> {
  const errors: Error[] = []
  page.on('pageerror', (error) => {
    errors.push(error)
  })
  await page.route('**/api/auth/refresh', (route) =>
    fulfillWith(route, role === 'ops' ? 'auth/refresh.ops' : 'auth/refresh.ok'),
  )
  await serveWorkspaceShell(page)
  await page.route('**/api/user/symbols', (route) => fulfillWith(route, 'user/symbols.ok'))
  const governance = analysisCapture('governanceFull')
  const candidate = {
    role: 'canary',
    modelName: 'linear-candidate',
    modelVersion: 'linear-candidate-2026-10',
    status: 'CANDIDATE',
    artifactSha256: 'abcdef0123456789abcdef',
  }
  await page.route('**/api/analysis/model/governance?*', (route) =>
    route.fulfill(
      json({
        ...governance,
        physicalRegistry: {
          ...governance.physicalRegistry,
          entries: [...governance.physicalRegistry.entries, candidate],
        },
      }),
    ),
  )
  await page.route('**/api/analysis/model/scorecard?*', (route) => route.fulfill(json(analysisCapture('scorecard'))))
  return { errors }
}

test.describe('model governance', () => {
  test('a plain user sees the governance without any way to change it', async ({ page }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    const { errors } = await serveModels(page, 'user')
    await page.goto('/models')
    const registry = page.getByRole('region', { name: '模型 Registry' })
    await expect(registry).toContainText('Registry PASS')
    await expect(registry.getByRole('button', { name: '审批' })).toHaveCount(0)
    await expect(page.getByRole('region', { name: '当前状态' })).toContainText('回滚到冠军模型')
    expect(errors).toEqual([])
  })

  for (const theme of ['dark', 'light'] as const) {
    test(`OPS can open an approval, and the page meets WCAG 2.1 AA in the ${theme} theme`, async ({ page }) => {
      await page.setViewportSize({ width: 1440, height: 900 })
      const { errors } = await serveModels(page, 'ops')
      await page.goto('/models?hours=168')
      const registry = page.getByRole('region', { name: '模型 Registry' })
      await expect(registry.getByRole('button', { name: '审批' })).toBeVisible()
      await page.evaluate((value) => document.documentElement.setAttribute('data-theme', value), theme)
      expect((await axe(page)).violations).toEqual([])

      await registry.getByRole('button', { name: '审批' }).click()
      const dialog = page.getByRole('dialog', { name: '审批模型制品' })
      await expect(dialog.getByRole('button', { name: '确认审批' })).toBeDisabled()
      expect((await axe(page)).violations).toEqual([])
      expect(errors).toEqual([])
    })
  }

  test('fits a phone without scrolling sideways', async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    const { errors } = await serveModels(page, 'ops')
    await page.goto('/models')
    await expect(page.getByRole('region', { name: '模型 Registry' })).toContainText('Registry PASS')
    expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0)
    expect(errors).toEqual([])
  })
})
