import { describe, expect, it } from 'vitest'

import { confluenceFrom } from '@/domains/analysis/model/confluence'
import { governanceDecisionFrom } from '@/domains/analysis/model/models'
import { riskDecisionFrom } from '@/domains/analysis/model/risk'
import type { QualityIncident } from '@/domains/monitor'
import { conclusionOf, type ConclusionInput } from '@/pages/analysis/conclusion'

const nothing: ConclusionInput = {
  confluence: undefined,
  risk: undefined,
  governance: undefined,
  incident: undefined,
  quality: undefined,
  sources: undefined,
}

const toneOf = (input: Partial<ConclusionInput>, id: string): string | undefined =>
  conclusionOf({ ...nothing, ...input }).find((criterion) => criterion.id === id)?.tone

const risk = (decisionStatus: string, gate?: string) =>
  riskDecisionFrom({ decisionStatus, ...(gate === undefined ? {} : { preTradeGate: { status: gate } }) })

const model = (status: string) => governanceDecisionFrom({ governance: { decision: { status } } })

const sources = (status: 'healthy' | 'degraded' | 'starting') => ({
  status,
  coverage: 0.5,
  minHealthyCoverage: undefined,
  healthySymbols: undefined,
  degradedSymbols: undefined,
  activeSymbols: undefined,
  connections: [],
  at: undefined,
})

const incident: QualityIncident = {
  state: 'pass',
  severity: undefined,
  lifecycle: 'closed',
  operatorActionRequired: undefined,
  reasons: [],
  quarantined: undefined,
  at: undefined,
}

const data = (input: Partial<ConclusionInput>) => conclusionOf({ ...nothing, ...input })[3]

describe('the analysis conclusion', () => {
  it('calls nothing fine that was not read', () => {
    expect(conclusionOf(nothing).map((criterion) => [criterion.tone, criterion.state])).toEqual([
      ['unknown', '未读取'],
      ['unknown', '未读取'],
      ['unknown', '未读取'],
      ['unknown', '未知'],
    ])
  })

  it('weighs the risk decision and its gate together, the worse one winning', () => {
    expect(toneOf({ risk: risk('READY', 'PASS') }, 'risk')).toBe('ok')
    expect(toneOf({ risk: risk('READY', 'WARN') }, 'risk')).toBe('warning')
    expect(toneOf({ risk: risk('READY', 'BLOCK') }, 'risk')).toBe('critical')
    expect(toneOf({ risk: risk('WATCH_ONLY', 'PASS') }, 'risk')).toBe('warning')
    expect(toneOf({ risk: risk('READY') }, 'risk')).toBe('unknown')
    expect(conclusionOf({ ...nothing, risk: risk('READY') })[1]?.figure).toBe('门禁未报告')
  })

  it('calls agreeing timeframes fine and everything else a warning', () => {
    expect(toneOf({ confluence: confluenceFrom({ status: 'STRONG_CONFLUENCE' }) }, 'confluence')).toBe('ok')
    expect(toneOf({ confluence: confluenceFrom({ status: 'DIVERGENCE' }) }, 'confluence')).toBe('warning')
    expect(conclusionOf({ ...nothing, confluence: confluenceFrom({ status: 'MIXED' }) })[0]?.figure).toBe('覆盖未知')
  })

  it('flags a rollback or a review, and an absence of outcomes as unknown', () => {
    expect(toneOf({ governance: model('ROLLBACK_TO_CHAMPION') }, 'model')).toBe('warning')
    expect(toneOf({ governance: model('HOLD_CHAMPION') }, 'model')).toBe('ok')
    expect(toneOf({ governance: model('NO_OUTCOME_DATA') }, 'model')).toBe('unknown')
  })

  it('reads data trust from quality and sources, starting sources being unknown', () => {
    expect(data({ incident, sources: sources('healthy') })).toMatchObject({ tone: 'ok', state: '可信' })
    expect(data({ incident, sources: sources('degraded') })).toMatchObject({ tone: 'warning', state: '行情源降级' })
    expect(data({ incident, sources: sources('starting') })).toMatchObject({ tone: 'unknown' })
    expect(data({ incident: { ...incident, state: 'alert' }, sources: sources('healthy') })?.tone).toBe('critical')
  })
})
