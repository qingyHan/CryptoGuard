import { describe, expect, it } from 'vitest'

import { confluenceFrom, riskFlagText } from '@/domains/analysis/model/confluence'
import { attributionFrom, correlationFrom, exchangeFlowFrom } from '@/domains/analysis/model/context'
import { countIn, momentIn, numberIn, textIn } from '@/domains/analysis/model/fields'
import { driftFrom, governanceDecisionFrom, outcomesFrom } from '@/domains/analysis/model/models'
import { decisionQualityFrom } from '@/domains/analysis/model/quality'
import { reportFrom } from '@/domains/analysis/model/report'
import { riskDecisionFrom } from '@/domains/analysis/model/risk'

describe('reading analysis fields at their edges', () => {
  it('refuses responses that are not objects', () => {
    for (const read of [
      confluenceFrom,
      correlationFrom,
      exchangeFlowFrom,
      governanceDecisionFrom,
      decisionQualityFrom,
      attributionFrom,
    ]) {
      expect(() => read('text')).toThrow(TypeError)
    }
  })

  it('reads times given as seconds, milliseconds, zoned or zone-less text, and nothing else', () => {
    expect(momentIn({ at: 1_760_000_000 }, 'at')).toBe(1_760_000_000_000)
    expect(momentIn({ at: 1_760_000_000_123 }, 'at')).toBe(1_760_000_000_123)
    expect(momentIn({ at: '2026-10-21 03:00:00' }, 'at')).toBe(Date.parse('2026-10-21T03:00:00Z'))
    expect(momentIn({ at: '2026-10-21T03:00:00+08:00' }, 'at')).toBe(Date.parse('2026-10-20T19:00:00Z'))
    for (const at of [0, -5, Number.NaN, '', 'later', true]) expect(momentIn({ at }, 'at')).toBeUndefined()
  })

  it('reads numbers, counts and text strictly', () => {
    expect(numberIn({ a: '1e999' }, 'a')).toBeUndefined()
    expect(numberIn({ a: null, b: 2 }, 'a', 'b')).toBe(2)
    expect(countIn({ a: 1.5 }, 'a')).toBeUndefined()
    expect(countIn({ a: -1 }, 'a')).toBeUndefined()
    expect(textIn({ a: '  ' }, 'a')).toBeUndefined()
    expect(textIn({ a: 7 }, 'a')).toBeUndefined()
  })

  it('skips a timeframe without a name and says unknown flags as they are', () => {
    const confluence = confluenceFrom({
      timeframes: [{ direction: 'BULLISH' }, { timeframe: '5m', direction: 'BULLISH', latest_ts: 1_760_000_000 }],
    })
    expect(confluence.timeframes).toEqual([
      {
        timeframe: '5m',
        direction: 'up',
        strength: undefined,
        rsi: undefined,
        macd: undefined,
        volatility: undefined,
        latestAt: 1_760_000_000_000,
      },
    ])
    expect(riskFlagText('1h:SOMETHING')).toBe('1h:SOMETHING')
    expect(riskFlagText('15m:OVERSOLD')).toBe('15m 超卖（RSI ≤ 30）')
    expect(riskFlagText('SHORT_TERM_DIVERGENCE')).toBe('短周期与长周期方向相反')
  })

  it('refuses a correlation without a matrix, and keeps flow windows without a start last', () => {
    expect(() => correlationFrom({ symbols: ['A'] })).toThrow(TypeError)
    const flow = exchangeFlowFrom({
      summary: { recentHours: 24 },
      items: [{ netflowUsd: 1 }, { windowStart: 1_760_000_000_000 }],
    })
    expect(flow.recentHours).toBe(24)
    expect(flow.windows.map((window) => window.start)).toEqual([1_760_000_000_000, undefined])
  })

  it('drops drift without a time and orders outcome rows by evaluation, then signal time', () => {
    expect(driftFrom({ items: [{ drift_score: 1 }] })).toEqual([])
    const outcomes = outcomesFrom({
      items: [
        { signal_ts: '2026-10-20T09:00:00', horizon_minutes: 5 },
        { evaluated_at: '2026-10-20T10:00:00', horizon_minutes: 5 },
        {},
      ],
    })
    expect(outcomes.rows.map((row) => row.evaluatedAt ?? row.signalAt)).toEqual([
      Date.parse('2026-10-20T10:00:00Z'),
      Date.parse('2026-10-20T09:00:00Z'),
      undefined,
    ])
    expect(outcomes.horizon).toEqual({ kind: 'one', minutes: 5 })
  })

  it('reads the KPI scope written as numbers, and sources without a name', () => {
    const quality = decisionQualityFrom({
      decisionQualityScopeOutcomeHorizonMinutes: 30,
      decisionQualityScopeLookbackHours: 72,
      decisionQualitySourceBreakdown: [{}],
    })
    expect(quality.scope).toMatchObject({ horizonMinutes: '30', lookbackHours: '72' })
    expect(quality.sources[0]?.source).toBe('UNKNOWN')
    expect(decisionQualityFrom({ paperTradingFixedHorizonOutcomeCount: 3 }).fixedHorizon).toMatchObject({
      state: 'ready',
      count: 3,
      avgMaeBps: undefined,
    })
  })

  it('reads volume anomalies and an attribution without its optional parts', () => {
    const report = reportFrom({
      anomalies: { volumeAnomalies: [{ ts: '2026-10-21T03:00:00', type: '成交量异常', volume: 12, avgVolume: 3 }] },
    })
    expect(report.anomalies.volume).toEqual([
      { at: Date.parse('2026-10-21T03:00:00Z'), kind: '成交量异常', volume: 12, average: 3 },
    ])
    expect(attributionFrom({ runId: 'r' })).toMatchObject({ pnl: { min: undefined }, bySignal: [] })
  })

  it('reads a gate with nothing in the way (primary reason NONE) as having no primary reason', () => {
    expect(
      riskDecisionFrom({ preTradeGate: { status: 'PASS', primaryReason: 'NONE' } }).gate.primaryReason,
    ).toBeUndefined()
    expect(
      riskDecisionFrom({ preTradeGate: { status: 'WARN', primaryReason: 'EXPOSURE_WARN_THRESHOLD' } }).gate
        .primaryReason,
    ).toBe('EXPOSURE_WARN_THRESHOLD')
  })
})
