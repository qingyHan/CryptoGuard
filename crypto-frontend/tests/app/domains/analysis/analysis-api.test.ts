import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'

import {
  fetchCorrelation,
  fetchDecisionQuality,
  fetchDrift,
  fetchExchangeFlow,
  fetchGovernanceDecision,
  fetchOutcomes,
  fetchReport,
  fetchSignalTimeline,
} from '@/domains/analysis/api/analysis-api'
import { createHttpClient } from '@/shared/lib/http'
import { createSession } from '@/shared/lib/session'
import { analysisCapture, envelopeOf } from '@test/fixtures/analysis'
import { server } from '@test/msw/server'

function clientOf() {
  const session = createSession({
    refresh: vi.fn<(signal: AbortSignal) => Promise<null>>(async () => null),
    channel: null,
    locks: null,
  })
  session.signIn('token-1', 7, session.revision())
  return createHttpClient({ session })
}

const signal = (): AbortSignal => new AbortController().signal

/** Answers `path` with `data`, keeping the query strings it was asked with. */
function recordQueries(path: string, data: unknown): string[] {
  const queries: string[] = []
  server.use(
    http.get(path, ({ request }) => {
      queries.push(new URL(request.url).search)
      return HttpResponse.json(envelopeOf(data))
    }),
  )
  return queries
}

describe('the analysis requests', () => {
  it('reads the comprehensive report by path rather than the separate trend and indicator endpoints [D-A7-01→M60] [D-A7-03→M60] [D-A7-05→M60]', async () => {
    const queries = recordQueries('/api/analysis/report/BTC-USDT', analysisCapture('report'))
    const report = await fetchReport(clientOf(), 'BTC-USDT', signal())
    expect(queries).toEqual([''])
    expect(report.trend.rawDirection).toBe('震荡')
  })

  it('asks for the correlation of the pairs, joined once, over the last day [D-A7-02] [D-A7-04→M60]', async () => {
    const queries = recordQueries('/api/analysis/correlation', analysisCapture('correlation'))
    await fetchCorrelation(clientOf(), ['BTC-USDT', 'ETH-USDT', 'SOL-USDT'], signal())
    expect(new URLSearchParams(queries[0]).getAll('symbols')).toEqual(['BTC-USDT,ETH-USDT,SOL-USDT'])
    expect(new URLSearchParams(queries[0]).get('hours')).toBe('24')
  })

  it('refuses fewer than two or more than twenty pairs before asking', async () => {
    const queries = recordQueries('/api/analysis/correlation', analysisCapture('correlation'))
    await expect(fetchCorrelation(clientOf(), ['BTC-USDT'], signal())).rejects.toBeInstanceOf(RangeError)
    const many = Array.from({ length: 21 }, (_, index) => `C${String(index)}-USDT`)
    await expect(fetchCorrelation(clientOf(), many, signal())).rejects.toBeInstanceOf(RangeError)
    expect(queries).toEqual([])
  })

  it('asks for 120 signals of the page’s timeframe, naming no model [D-A7-06]', async () => {
    const queries = recordQueries('/api/analysis/model/signals', { items: [] })
    await fetchSignalTimeline(clientOf(), 'BTC-USDT', '1m', signal())
    expect(Object.fromEntries(new URLSearchParams(queries[0]))).toEqual({
      symbol: 'BTC-USDT',
      timeframe: '1m',
      limit: '120',
    })
  })

  it('reads the slower reads with their own windows [D-A7-34→M60]', async () => {
    const flow = recordQueries('/api/analysis/onchain/exchange-flow', analysisCapture('flow'))
    const drift = recordQueries('/api/analysis/model/drift', { items: [] })
    const outcomes = recordQueries('/api/analysis/model/outcomes', analysisCapture('outcomes'))
    const governance = recordQueries('/api/analysis/model/governance', analysisCapture('governance'))
    const client = clientOf()
    await fetchExchangeFlow(client, 'BTC-USDT', signal())
    await fetchDrift(client, 'BTC-USDT', signal())
    await fetchOutcomes(client, 'BTC-USDT', signal())
    await fetchGovernanceDecision(client, 'BTC-USDT', signal())
    expect(Object.fromEntries(new URLSearchParams(flow[0]))).toEqual({
      symbol: 'BTC-USDT',
      recentHours: '72',
      limit: '24',
    })
    expect(Object.fromEntries(new URLSearchParams(drift[0]))).toEqual({ symbol: 'BTC-USDT', limit: '48' })
    expect(Object.fromEntries(new URLSearchParams(outcomes[0]))).toEqual({ symbol: 'BTC-USDT', limit: '120' })
    expect(Object.fromEntries(new URLSearchParams(governance[0]))).toEqual({ symbol: 'BTC-USDT', recentHours: '72' })
  })

  it('asks for the KPIs with the timeframe as outcome minutes, the last 72 hours and the trigger anchor', async () => {
    const queries = recordQueries('/api/cognition/kpi', {})
    await fetchDecisionQuality(clientOf(), 'BTC-USDT', '15m', signal())
    expect(Object.fromEntries(new URLSearchParams(queries[0]))).toEqual({
      symbol: 'BTC-USDT',
      decisionQualityOutcomeHorizonMinutes: '15',
      decisionQualityLookbackHours: '72',
      decisionQualityWindowAnchor: 'DECISION_TRIGGER_TS_MS',
      paperTradingInterval: '15m',
    })
  })

  it('refuses a model response in the old shape: a bare list [D-A7-28→M60]', async () => {
    server.use(http.get('/api/analysis/model/drift', () => HttpResponse.json(envelopeOf([{ ts: 1 }]))))
    await expect(fetchDrift(clientOf(), 'BTC-USDT', signal())).rejects.toMatchObject({ kind: 'contract' })
  })
})
