import { describe, expect, it } from 'vitest'

import { navigationFor, type NavigationEntry } from '@/app/shell/navigation'
import { NAVIGATION } from '@/app/shell/navigation'

// The registry's own entries stand in for workspaces: only the grouping and filtering are under test.
const [settings] = NAVIGATION
if (settings === undefined) throw new Error('The navigation registry is empty.')
const entry = (label: string, group: NavigationEntry['group'], roles?: readonly string[]): NavigationEntry => ({
  ...settings,
  label,
  group,
  ...(roles === undefined ? {} : { roles }),
})

const entries: NavigationEntry[] = [
  entry('数据血缘', 'operate'),
  entry('运行总览', 'observe'),
  entry('交易对管理', 'operate', ['ROLE_ADMIN']),
  entry('存储治理', 'operate', ['ROLE_ADMIN', 'ROLE_OPS']),
  entry('预警管理', 'investigate'),
  entry('设置', 'footer'),
]

const labels = (navigation: ReturnType<typeof navigationFor>): unknown => ({
  groups: navigation.groups.map((group) => [group.label, group.entries.map((item) => item.label)]),
  footer: navigation.footer.map((item) => item.label),
})

describe('navigationFor', () => {
  it('orders the groups as a shift works through them, whatever the order of the entries [A-S7-26]', () => {
    expect(labels(navigationFor(entries, ['ROLE_ADMIN']))).toEqual({
      groups: [
        ['观察', ['运行总览']],
        ['调查', ['预警管理']],
        ['数据与运行', ['数据血缘', '交易对管理', '存储治理']],
      ],
      footer: ['设置'],
    })
  })

  it('hides what the user’s roles do not allow [A-W7-01] [A-W7-21]', () => {
    expect(labels(navigationFor(entries, ['ROLE_USER']))).toEqual({
      groups: [
        ['观察', ['运行总览']],
        ['调查', ['预警管理']],
        ['数据与运行', ['数据血缘']],
      ],
      footer: ['设置'],
    })
    expect(labels(navigationFor(entries, ['ops']))).toMatchObject({
      groups: [expect.anything(), expect.anything(), ['数据与运行', ['数据血缘', '存储治理']]],
    })
  })

  it('drops a group the role filter leaves empty, so no heading stands alone [A-W7-01]', () => {
    const adminOnly = [entry('交易对管理', 'operate', ['ROLE_ADMIN']), entry('设置', 'footer')]
    expect(labels(navigationFor(adminOnly, ['ROLE_USER']))).toEqual({ groups: [], footer: ['设置'] })
  })

  it('lists only pages that exist: the dashboard, the market, the arbitrage, the alerts, the investigation, the analysis, the models, the strategies, the backtests, the paper trading, the quality quarantine, the pair configuration, the storage governance, the data lineage, the settings page and the design walkthrough [A-S7-26]', () => {
    expect(NAVIGATION.map((item) => [item.to, item.group])).toEqual([
      ['/dashboard', 'observe'],
      ['/market', 'observe'],
      ['/arbitrage', 'observe'],
      ['/alerts', 'investigate'],
      ['/copilot', 'investigate'],
      ['/analysis', 'investigate'],
      ['/models', 'investigate'],
      ['/strategies', 'verify'],
      ['/backtest', 'verify'],
      ['/paper-trading', 'verify'],
      ['/dq-quarantine', 'operate'],
      ['/symbol-management', 'operate'],
      ['/storage-governance', 'operate'],
      ['/data-lineage', 'operate'],
      ['/settings', 'footer'],
      ['/design', 'palette'],
    ])
  })

  it('keeps palette-only pages out of the sidebar', () => {
    const navigation = navigationFor(NAVIGATION, ['ROLE_USER'])
    expect(navigation.footer.map((item) => item.label)).toEqual(['设置'])
    expect(navigation.paletteOnly.map((item) => item.label)).toEqual(['设计走查'])
  })
})

/** The pages of the operate group a session with these roles is offered. */
const operate = (roles: readonly string[]) =>
  navigationFor(NAVIGATION, roles)
    .groups.find((group) => group.id === 'operate')
    ?.entries.map((item) => item.to) ?? []

describe('navigationFor · storage governance', () => {
  it('lists storage governance for administrators and operators only [E-G7-29]', () => {
    expect(operate(['ROLE_ADMIN'])).toContain('/storage-governance')
    expect(operate(['ROLE_USER', 'ROLE_OPS'])).toContain('/storage-governance')
    expect(operate(['ROLE_USER'])).not.toContain('/storage-governance')
    // The lineage is open to every signed-in account.
    expect(operate(['ROLE_USER'])).toContain('/data-lineage')
  })
})

describe('navigationFor · the investigation', () => {
  it('offers the investigation to a plain user, as a workspace of the investigate group [A-S7-29] [A-W7-21]', () => {
    const copilot = NAVIGATION.find((item) => item.to === '/copilot')
    expect(copilot?.roles).toBeUndefined()
    const investigate = navigationFor(NAVIGATION, ['ROLE_USER']).groups.find((group) => group.id === 'investigate')
    expect(investigate?.entries.map((item) => item.to)).toContain('/copilot')
  })
})
