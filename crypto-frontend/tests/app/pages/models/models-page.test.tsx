import { act, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { beforeAll, describe, expect, it } from 'vitest'

import { analysisCapture, envelopeOf } from '@test/fixtures/analysis'
import { respondWith } from '@test/msw/samples'
import { server } from '@test/msw/server'
import { renderRoute } from '@test/render-route'

beforeAll(async () => {
  await Promise.all([import('@/app/shell'), import('@/pages/models'), import('@/shared/ui/dialog/dialog-impl')])
}, 30_000)

const ok = (data: unknown) => HttpResponse.json(envelopeOf(data))

/** A registry row as the backend writes it. */
type RegistryRow = Readonly<Record<string, string>>

const rows = (list: RegistryRow[]): RegistryRow[] => list

/** The captured governance with the registry the baseline's panel test used, plus a candidate. */
function governanceWith(overrides: { gateStatus?: string } = {}) {
  const captured = analysisCapture('governanceFull')
  return {
    ...captured,
    governance: {
      ...captured.governance,
      gate: { ...captured.governance.gate, gateStatus: overrides.gateStatus ?? 'CANARY_BLOCKED' },
    },
    physicalRegistry: {
      physicalRegistryEnabled: true,
      ready: true,
      status: 'PASS',
      reasons: [],
      evaluatedAt: 1_792_554_007_517,
      entries: rows([
        {
          role: 'baseline',
          modelName: 'stat-v1',
          modelVersion: 'stat-v1.physical-v2',
          featureVersion: 'technical-1m',
          trainingWindow: 'deterministic',
          artifactSha256: 'c6bebea94fb82254ccfc6519877f04d42f3c093f5a638472c23445da24aff4b1',
          status: 'ACTIVE',
          registeredBy: 'system',
          promotedAt: '2026-10-16T15:08:56.497',
        },
      ]),
      audits: [
        {
          modelName: 'stat-v1',
          modelVersion: 'stat-v1.physical-v2',
          changeType: 'BOOTSTRAPPED',
          status: 'ACTIVE',
          reason: 'mysql-init-seed',
          operator: 'system',
          createdAt: '2026-10-16T15:08:56',
        },
      ],
    },
  }
}

const CANDIDATE = {
  role: 'canary',
  modelName: 'linear-candidate',
  modelVersion: 'linear-candidate-2026-10',
  featureVersion: 'technical-1m',
  trainingWindow: '2026-09',
  artifactSha256: 'abcdef0123456789abcdef',
  status: 'CANDIDATE',
  registeredBy: 'mlops',
}

/** The workspace and the governance reads; records registry writes and governance reads. */
function serveModels(options: { admin?: boolean; withCandidate?: boolean } = {}) {
  const writes: { action: string; body: unknown }[] = []
  let governanceReads = 0
  let governance = governanceWith()
  if (options.withCandidate === true) {
    governance = {
      ...governance,
      physicalRegistry: {
        ...governance.physicalRegistry,
        entries: [...governance.physicalRegistry.entries, CANDIDATE],
      },
    }
  }
  server.use(
    http.post('/api/auth/refresh', () => respondWith(options.admin === true ? 'auth/refresh.ops' : 'auth/refresh.ok')),
    http.get('/api/analysis/model/governance', () => {
      governanceReads += 1
      return ok(governance)
    }),
    http.get('/api/analysis/model/scorecard', () => ok(analysisCapture('scorecard'))),
    http.post('/api/analysis/model/registry/:action', async ({ request, params }) => {
      writes.push({ action: String(params['action']), body: await request.json() })
      return ok({
        action: 'APPROVE',
        target: { ...CANDIDATE, status: 'APPROVED' },
        retiredEntries: [],
        reason: '评分卡复核通过',
        operator: 'ops-alice',
        changedAt: '2026-10-22T03:00:00',
      })
    }),
  )
  return { writes, governanceReads: () => governanceReads }
}

async function renderModels(path = '/models') {
  const rendered = await renderRoute({ history: [path] })
  await screen.findByRole('heading', { name: '模型治理', level: 1 })
  return rendered
}

describe('model governance page', () => {
  it('shows champion and challenger, the decision in words, and a blocked challenger in the danger colour', async () => {
    serveModels()
    await renderModels()
    const current = await screen.findByRole('region', { name: '当前状态' })
    const champion = await within(current).findByRole('region', { name: '冠军（champion）' })
    expect(champion).toHaveTextContent('rule-baseline')
    expect(champion).toHaveTextContent('生效中')
    expect(champion).toHaveTextContent('流量 100%')
    expect(within(current).getByRole('region', { name: '挑战者（challenger）' })).toHaveTextContent('linear-candidate')
    const decision = within(current).getByRole('region', { name: '治理决策' })
    expect(decision).toHaveTextContent('回滚到冠军模型')
    expect(decision).toHaveTextContent('建议回滚是')
    const gate = screen.getByRole('region', { name: '门控' })
    const blocked = within(gate).getByText('挑战者被阻断')
    expect(blocked.className).toContain('bg-critical')
    expect(within(gate).getByRole('list', { name: '门控变更历史' })).toBeInTheDocument()
  })

  it('shows the registry with its readiness, versions and audit, read-only for a plain user [D-A7-18]', async () => {
    const served = serveModels({ withCandidate: true })
    await renderModels()
    const registry = await screen.findByRole('region', { name: '模型 Registry' })
    await within(registry).findByText('Registry PASS')
    expect(registry).toHaveTextContent('物理 Registry · 2 个模型条目 / 1 条审计')
    expect(within(registry).getAllByText('stat-v1.physical-v2').length).toBeGreaterThan(0)
    expect(within(registry).getByText('BOOTSTRAPPED')).toBeInTheDocument()
    expect(
      within(registry).getByTitle('c6bebea94fb82254ccfc6519877f04d42f3c093f5a638472c23445da24aff4b1'),
    ).toHaveTextContent('c6bebea94f…f4b1')
    expect(within(registry).queryByRole('button', { name: '审批' })).not.toBeInTheDocument()
    expect(registry).toHaveTextContent('审批、晋升与回滚仅 ADMIN / OPS 可用。')
    expect(served.writes).toEqual([])
  })

  it('lets OPS approve a candidate: states what it acts on, requires a reason, sends it as it is and names the server’s operator', async () => {
    const user = userEvent.setup()
    const served = serveModels({ admin: true, withCandidate: true })
    await renderModels()
    const registry = await screen.findByRole('region', { name: '模型 Registry' })
    await user.click(await within(registry).findByRole('button', { name: '审批' }))

    const dialog = await screen.findByRole('dialog', { name: '审批模型制品' })
    expect(dialog).toHaveTextContent('角色canary')
    expect(dialog).toHaveTextContent('版本linear-candidate-2026-10')
    expect(dialog).toHaveTextContent('它仍不接流量，晋升后才生效')
    const confirm = within(dialog).getByRole('button', { name: '确认审批' })
    expect(confirm).toBeDisabled()
    await user.type(within(dialog).getByRole('textbox', { name: /原因/ }), '   ')
    expect(confirm).toBeDisabled()
    await user.type(within(dialog).getByRole('textbox', { name: /原因/ }), '评分卡复核通过')
    const reads = served.governanceReads()
    await user.click(confirm)

    expect(await screen.findByText('已审批')).toBeInTheDocument()
    expect(screen.getByText(/操作人 ops-alice（服务端记录）/)).toBeInTheDocument()
    expect(served.writes).toEqual([
      {
        action: 'approve',
        body: {
          role: 'canary',
          modelName: 'linear-candidate',
          modelVersion: 'linear-candidate-2026-10',
          reason: '评分卡复核通过',
        },
      },
    ])
    await waitFor(() => {
      expect(served.governanceReads()).toBeGreaterThan(reads)
    })
  })

  it('says why a change was refused: no write role, or the registry’s own rule', async () => {
    const user = userEvent.setup()
    serveModels({ admin: true, withCandidate: true })
    let answer: Response = new HttpResponse(null, { status: 403 })
    server.use(http.post('/api/analysis/model/registry/:action', () => answer))
    await renderModels()
    const registry = await screen.findByRole('region', { name: '模型 Registry' })
    await user.click(await within(registry).findByRole('button', { name: '审批' }))
    const dialog = await screen.findByRole('dialog', { name: '审批模型制品' })
    await user.type(within(dialog).getByRole('textbox', { name: /原因/ }), '复核')
    await user.click(within(dialog).getByRole('button', { name: '确认审批' }))
    expect(await within(dialog).findByText('当前账号没有模型治理的写权限（仅 ADMIN / OPS）。')).toBeInTheDocument()

    answer = HttpResponse.json(
      { code: 400, message: 'model registry action approve requires status [CANDIDATE] but was ACTIVE' },
      { status: 400 },
    )
    await user.click(within(dialog).getByRole('button', { name: '确认审批' }))
    expect(await within(dialog).findByText(/未执行：model registry action approve requires status/)).toBeInTheDocument()
    expect(screen.queryByText('已审批')).not.toBeInTheDocument()
  })

  it('cannot be closed while the change is under way, so its answer cannot close another', async () => {
    const user = userEvent.setup()
    serveModels({ admin: true, withCandidate: true })
    let release: (() => void) | undefined
    const gate = new Promise<void>((resolve) => {
      release = resolve
    })
    server.use(
      http.post('/api/analysis/model/registry/:action', async () => {
        await gate
        return new HttpResponse(null, { status: 403 })
      }),
    )
    await renderModels()
    const registry = await screen.findByRole('region', { name: '模型 Registry' })
    await user.click(await within(registry).findByRole('button', { name: '审批' }))
    const dialog = await screen.findByRole('dialog', { name: '审批模型制品' })
    await user.type(within(dialog).getByRole('textbox', { name: /原因/ }), '复核')
    await user.click(within(dialog).getByRole('button', { name: '确认审批' }))
    expect(await within(dialog).findByRole('button', { name: '正在审批…' })).toBeDisabled()
    expect(within(dialog).getByRole('button', { name: '取消' })).toBeDisabled()
    await user.keyboard('{Escape}')
    expect(screen.getByRole('dialog', { name: '审批模型制品' })).toBeInTheDocument()
    await act(async () => {
      release?.()
      await gate
    })
    expect(await within(dialog).findByText('当前账号没有模型治理的写权限（仅 ADMIN / OPS）。')).toBeInTheDocument()
    expect(within(dialog).getByRole('button', { name: '取消' })).toBeEnabled()
  })

  it('sorts the scorecards by hit rate on request', async () => {
    const user = userEvent.setup()
    serveModels()
    await renderModels()
    const table = await screen.findByRole('table', { name: '模型对比评分卡' })
    await user.click(within(table).getByRole('button', { name: '命中率' }))
    expect(within(table).getByRole('columnheader', { name: '命中率' })).toHaveAttribute('aria-sort', 'descending')
    const rates = within(table)
      .getAllByRole('row')
      .slice(1)
      .map((row) => Number.parseFloat(row.querySelectorAll('td')[2]?.textContent ?? 'NaN'))
    expect(rates).toEqual(rates.toSorted((a, b) => b - a))
  })

  it('keeps the pair and window in the address', async () => {
    const user = userEvent.setup()
    serveModels()
    const { router } = await renderModels('/models?symbol=eth-usdt&hours=168')
    expect(screen.getByRole('combobox', { name: '交易对' })).toHaveValue('ETH-USDT')
    expect(screen.getByRole('radio', { name: '168h' })).toBeChecked()
    await user.click(screen.getByRole('radio', { name: '720h' }))
    expect(router.state.location.search).toMatchObject({ hours: '720' })
  })
})
