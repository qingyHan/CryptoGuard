import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'

import { fetchGovernance, transitionArtifact } from '@/domains/analysis/api/analysis-api'
import { analysisQueries } from '@/domains/analysis/api/queries'
import {
  governanceFrom,
  registryActionOf,
  scorecardFrom,
  transitionResultFrom,
  type RegistryEntry,
} from '@/domains/analysis/model/governance'
import { createHttpClient } from '@/shared/lib/http'
import { createPlatform } from '@/app/platform'
import { createQueryClient } from '@/app/query-client'
import { createSession } from '@/shared/lib/session'
import { analysisCapture, envelopeOf } from '@test/fixtures/analysis'
import { server } from '@test/msw/server'
import { fakeRealtime } from '@test/realtime'

function clientOf() {
  const session = createSession({
    refresh: vi.fn<(signal: AbortSignal) => Promise<null>>(async () => null),
    channel: null,
    locks: null,
  })
  session.signIn('token-1', 7, session.revision())
  return createHttpClient({ session })
}

const entry = (status: string): RegistryEntry => ({
  role: 'canary',
  model: 'linear-candidate',
  version: 'v1',
  featureVersion: undefined,
  trainingWindow: undefined,
  status,
  sha256: undefined,
  registeredBy: undefined,
  promotedAt: undefined,
  updatedAt: undefined,
})

describe('model governance', () => {
  it('reads the whole governance view: roles, decision flags, gate, registry and history, newest first', () => {
    const governance = governanceFrom(analysisCapture('governanceFull'))
    expect(governance.champion).toEqual({
      role: 'champion',
      model: 'rule-baseline',
      version: 'rule-baseline-2026-08',
      trainingWindow: 'deterministic-rule-spec-2026-08',
      traffic: 1,
      active: true,
    })
    expect(governance.challenger).toMatchObject({ model: 'linear-candidate', traffic: 0, active: false })
    expect(governance.decision).toMatchObject({
      status: 'ROLLBACK_TO_CHAMPION',
      rollbackRecommended: true,
      manualReviewRequired: false,
      automatedDecisionReady: true,
      challengerEligible: false,
      switchAllowed: true,
    })
    expect(governance.gate).toMatchObject({
      status: 'BASELINE_LOCKED',
      recommendation: 'KEEP_BASELINE',
      sampleCount: 26,
    })
    expect(governance.gate.hitRate).toBeCloseTo(0.7692, 6)
    expect(governance.registry).toMatchObject({ physical: true, ready: true, status: 'PASS' })
    expect(governance.registry.entries.map((each) => [each.role, each.status])).toEqual([
      ['baseline', 'ACTIVE'],
      ['canary', 'REGISTERED'],
    ])
    expect(governance.registry.audits[0]).toMatchObject({ change: 'BOOTSTRAPPED', operator: 'system' })
    const times = governance.history.map((change) => change.updatedAt ?? 0)
    expect(times).toEqual(times.toSorted((a, b) => b - a))
    expect(governance.history[0]?.change).toBe('ACTIVATED')
    expect(governance.historyStatus).toBe('UNREPORTED')
    expect(governance.registry.auditStatus).toBe('UNREPORTED')
  })

  it.each([
    ['AVAILABLE', [{ changeType: 'BOOTSTRAPPED' }], 'AVAILABLE'],
    ['PARTIAL', [{ changeType: 'BOOTSTRAPPED' }], 'PARTIAL'],
    ['EMPTY', [], 'EMPTY'],
    ['UNAVAILABLE', [], 'UNAVAILABLE'],
    ['NOT_APPLICABLE', [], 'NOT_APPLICABLE'],
    ['EMPTY', undefined, 'UNREPORTED'],
    ['EMPTY', [{ changeType: 'BOOTSTRAPPED' }], 'UNREPORTED'],
    ['AVAILABLE', [], 'UNREPORTED'],
    ['PARTIAL', 'not an array', 'UNREPORTED'],
    ['unrecognized', [], 'UNREPORTED'],
  ])('qualifies audit history when the backend reports %s and supplies %j', (status, rows, expected) => {
    const governance = governanceFrom({
      historyStatus: status,
      history: rows,
      physicalRegistry: { auditStatus: status, audits: rows },
    })

    expect(governance.historyStatus).toBe(expected)
    expect(governance.registry.auditStatus).toBe(expected)
  })

  it('reads the scorecards with hit rates as shares and refuses a response that is not an object', () => {
    const scorecard = scorecardFrom(analysisCapture('scorecard'))
    expect(scorecard.recommendation).toEqual({
      status: 'KEEP_BASELINE',
      model: 'rule-baseline',
      reason: 'baseline-still-best',
    })
    expect(scorecard.active[0]).toMatchObject({ model: 'rule-baseline', horizonMinutes: 5, sampleCount: 26 })
    expect(scorecard.active[0]?.hitRate).toBeCloseTo(0.7692, 6)
    expect(() => scorecardFrom([])).toThrow(TypeError)
    expect(() => governanceFrom(null)).toThrow(TypeError)
  })

  it('offers each transition only from the status the registry allows it from', () => {
    expect(registryActionOf(entry('CANDIDATE'))).toBe('approve')
    expect(registryActionOf(entry('APPROVED'))).toBe('promote')
    expect(registryActionOf(entry('RETIRED'))).toBe('rollback')
    for (const status of ['ACTIVE', 'REGISTERED', 'TRAINED']) expect(registryActionOf(entry(status))).toBeUndefined()
    expect(registryActionOf({ ...entry('ACTIVE'), status: undefined })).toBeUndefined()
  })

  it('reads a transition with the operator the server recorded', () => {
    expect(
      transitionResultFrom({
        action: 'PROMOTE',
        target: { role: 'canary', modelName: 'linear-candidate', modelVersion: 'v1', status: 'ACTIVE' },
        retiredEntries: [{ role: 'canary', modelName: 'linear-candidate', modelVersion: 'v0', status: 'RETIRED' }],
        reason: '评分卡达标',
        operator: 'ops-alice',
        changedAt: '2026-10-22T03:00:00',
      }),
    ).toMatchObject({
      action: 'PROMOTE',
      target: { version: 'v1', status: 'ACTIVE' },
      retired: [{ version: 'v0' }],
      operator: 'ops-alice',
      changedAt: Date.parse('2026-10-22T03:00:00Z'),
    })
    expect(() => transitionResultFrom('ok')).toThrow(TypeError)
  })

  it('reads governance with GET and changes the registry with POST, sending the body as it is [D-A7-07]', async () => {
    const gets: string[] = []
    const posts: { path: string; body: unknown }[] = []
    server.use(
      http.get('/api/analysis/model/governance', ({ request }) => {
        gets.push(new URL(request.url).search)
        return HttpResponse.json(envelopeOf(analysisCapture('governanceFull')))
      }),
      http.post('/api/analysis/model/registry/:action', async ({ request, params }) => {
        posts.push({ path: String(params['action']), body: await request.json() })
        return HttpResponse.json(envelopeOf({ action: 'APPROVE', operator: 'ops-alice' }))
      }),
    )
    const client = clientOf()
    await fetchGovernance(client, 'BTC-USDT', 168, new AbortController().signal)
    const body = { role: 'canary', modelName: 'linear-candidate', modelVersion: 'v1', reason: '复核通过' }
    await transitionArtifact(client, 'approve', body)
    await transitionArtifact(client, 'promote', body)
    await transitionArtifact(client, 'rollback', body)
    expect(Object.fromEntries(new URLSearchParams(gets[0]))).toEqual({ symbol: 'BTC-USDT', recentHours: '168' })
    expect(posts).toEqual([
      { path: 'approve', body },
      { path: 'promote', body },
      { path: 'rollback', body },
    ])
  })

  it('refreshes each read at its own cadence, the attribution never [D-A7-35→M60]', () => {
    const platform = createPlatform(createQueryClient(), { channel: null, locks: null, realtime: fakeRealtime().open })
    expect(analysisQueries.report(platform, 'BTC-USDT').refetchInterval).toBe(60_000)
    expect(analysisQueries.timeline(platform, 'BTC-USDT', '1m').refetchInterval).toBe(60_000)
    expect(analysisQueries.exchangeFlow(platform, 'BTC-USDT').refetchInterval).toBe(180_000)
    expect(analysisQueries.correlation(platform, ['A-B', 'C-D']).refetchInterval).toBe(180_000)
    expect(analysisQueries.drift(platform, 'BTC-USDT').refetchInterval).toBe(300_000)
    expect(analysisQueries.governanceFull(platform, 'BTC-USDT', 72).refetchInterval).toBe(300_000)
    expect(analysisQueries.decisionQuality(platform, 'BTC-USDT', '1m').refetchInterval).toBe(300_000)
    expect(analysisQueries.attribution(platform, 'run-1').refetchInterval).toBeUndefined()
  })

  it('reads a sparse governance view: no roles, the readiness standing in for the registry, rows without names left out', () => {
    const governance = governanceFrom({
      governance: { recentHours: 168, registry: { ready: false, status: 'FAIL', reasons: ['registry-empty'] } },
      physicalRegistry: {
        entries: [{ modelName: 'only-a-name' }, { modelName: 'm', modelVersion: 'v' }],
        audits: [{ changeType: 'B' }, { changeType: 'A', createdAt: '2026-10-20T00:00:00' }],
      },
      history: [{ changeType: 'X' }, { changeType: 'Y', updatedAt: 1_792_000_000_000 }],
    })
    expect(governance).toMatchObject({ recentHours: 168, champion: undefined, challenger: undefined })
    expect(governance.registry).toMatchObject({ ready: false, status: 'FAIL', reasons: ['registry-empty'] })
    expect(governance.registry.entries.map((each) => each.model)).toEqual(['m'])
    expect(governance.registry.audits.map((audit) => audit.change)).toEqual(['A', 'B'])
    expect(governance.history.map((change) => change.change)).toEqual(['Y', 'X'])
  })

  it('reads scorecard rows without a model as nothing, and an adverse excursion as never negative', () => {
    const scorecard = scorecardFrom({
      items: [
        { hit_rate: 50 },
        { modelName: 'm', avgMaxAdverseExcursionBps: -2, latestSignalTs: '2026-10-20T00:00:00' },
      ],
      activeItems: [{ model_name: 'n' }],
    })
    expect(scorecard.compared).toEqual([
      expect.objectContaining({ model: 'm', avgMaeBps: 0, latestAt: Date.parse('2026-10-20T00:00:00Z') }),
    ])
    expect(scorecard.active[0]).toMatchObject({ model: 'n', avgMaeBps: undefined, hitRate: undefined })
    expect(scorecard.recommendation).toEqual({ status: undefined, model: undefined, reason: undefined })
  })

  it('reads the empty gate snapshot (NO_DATA, no sample) without its unmeasured zeros', () => {
    const governance = governanceFrom({
      governance: { gate: { gateStatus: 'NO_DATA', sampleCount: 0, hitRate: 0, avgAlignedReturnBps: 0 } },
    })
    expect(governance.gate).toMatchObject({
      status: 'NO_DATA',
      sampleCount: 0,
      hitRate: undefined,
      avgAlignedReturnBps: undefined,
    })
  })
})
