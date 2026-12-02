import { describe, expect, it } from 'vitest'

import { confluenceFrom, riskFlagText } from '@/domains/analysis/model/confluence'
import { attributionFrom, correlationFrom, exchangeFlowFrom } from '@/domains/analysis/model/context'
import {
  driftFrom,
  driftReportFrom,
  governanceDecisionFrom,
  modelItemsOf,
  outcomesFrom,
  signalTimelineFrom,
} from '@/domains/analysis/model/models'
import { decisionQualityFrom, minutesOfTimeframe } from '@/domains/analysis/model/quality'
import { bandZoneOf, kdjZoneOf, reportFrom, rsiZoneOf } from '@/domains/analysis/model/report'
import { reasonText, riskDecisionFrom } from '@/domains/analysis/model/risk'
import { analysisCapture, riskWithKnownPosition, riskWithUnknownPosition } from '@test/fixtures/analysis'

describe('the comprehensive report', () => {
  it('reads the backend’s Chinese direction and sentiment into closed sets, and all five levels', () => {
    const report = reportFrom(analysisCapture('report'))
    expect(report.trend).toMatchObject({ direction: 'sideways', rawDirection: '震荡', strength: 40 })
    expect(report.trend.fromMa20).toBeCloseTo((82770.6 - 82794.4965) / 82794.4965, 8)
    expect(report.sentiment).toMatchObject({ label: 'neutral', score: 44, signal: '等待突破' })
    expect(report.sentiment.drivers.map((driver) => [driver.name, driver.direction])).toEqual([
      ['RSI', 'up'],
      ['MACD', 'down'],
      ['趋势', 'sideways'],
      ['波动率', 'up'],
      ['动量', 'down'],
    ])
    expect(report.levels).toEqual({
      resistance2: 84085.93333333,
      resistance1: 83428.26666666,
      pivot: 82374.33333333,
      support1: 81716.66666666,
      support2: 80662.73333333,
      toResistance: 0.79,
      toSupport: 1.27,
    })
    expect(report.macd).toEqual({ dif: 84.68404822836352, dea: 113.24920953, histogram: -57.13032260327296 })
    expect(report.generatedAt).toBe(Date.parse('2026-10-21T03:40:06Z'))
    expect(report.anomalies.price).toEqual([
      { at: Date.parse('2026-10-21T03:13:59Z'), kind: 'EWMA价格异常', price: 82750.9, change: '0.0107%', zScore: 4.08 },
    ])
  })

  it('knows every sentiment label the backend writes', () => {
    const labels = ['极度贪婪', '乐观', '中性', '悲观', '极度恐慌'].map(
      (sentiment) => reportFrom({ sentiment: { sentiment } }).sentiment.label,
    )
    expect(labels).toEqual(['extreme-greed', 'optimistic', 'neutral', 'pessimistic', 'extreme-fear'])
    expect(reportFrom({ trend: { direction: '上涨' } }).trend.direction).toBe('up')
    expect(reportFrom({ trend: { direction: '下跌' } }).trend.direction).toBe('down')
    expect(reportFrom({ trend: { direction: '盘整' } }).trend).toMatchObject({
      direction: undefined,
      rawDirection: '盘整',
    })
  })

  it('reads explicitly missing indicators for too few candles as unknown', () => {
    const report = reportFrom({
      indicators: {
        macd: null,
        kdj: null,
        bollinger: null,
      },
    })
    expect(report).toMatchObject({ macd: undefined, kdj: undefined, bollinger: undefined, rsi: undefined })
  })

  it('preserves fully measured zero MACD and neutral KDJ instead of guessing missing data from their values', () => {
    const report = reportFrom({
      indicators: { macd: { dif: 0, dea: 0, macd: 0 }, kdj: { k: 50, d: 50, j: 50 }, rsi: 50 },
    })
    expect(report.macd).toEqual({ dif: 0, dea: 0, histogram: 0 })
    expect(report.kdj).toEqual({ k: 50, d: 50, j: 50 })
    expect(report.rsi).toBe(50)
  })

  it('keeps zero where zero was measured, and leaves out what is missing', () => {
    const report = reportFrom({
      volatility: { currentVolatility: 0, averageVolatility: '0.002' },
      anomalies: { totalAnomalies: 0 },
    })
    expect(report.volatility).toMatchObject({ current: 0, average: 0.002 })
    expect(report.anomalies.total).toBe(0)
    expect(report.price).toBeUndefined()
    expect(report.trend.strength).toBeUndefined()
    expect(() => reportFrom([])).toThrow(TypeError)
  })

  it('places RSI, the bands and KDJ in their zones', () => {
    expect([rsiZoneOf(71), rsiZoneOf(29), rsiZoneOf(50)]).toEqual(['overbought', 'oversold', 'neutral'])
    const bands = { upper: 110, middle: 100, lower: 90, bandwidth: undefined }
    expect([bandZoneOf(110, bands), bandZoneOf(90, bands), bandZoneOf(100, bands)]).toEqual([
      'above',
      'below',
      'inside',
    ])
    expect([
      kdjZoneOf({ k: 1, d: 1, j: 81 }),
      kdjZoneOf({ k: 1, d: 1, j: 19 }),
      kdjZoneOf({ k: 60, d: 50, j: 50 }),
      kdjZoneOf({ k: 40, d: 50, j: 50 }),
    ]).toEqual(['overbought', 'oversold', 'golden', 'dead'])
  })
})

describe('the confluence and the risk decision', () => {
  it('reads the confluence with its missing timeframes and says its risk flags in words', () => {
    const confluence = confluenceFrom(analysisCapture('confluence'))
    expect(confluence).toMatchObject({
      status: 'INSUFFICIENT_DATA',
      dominant: 'down',
      confidence: 77.019,
      available: 1,
      expected: 4,
      missing: ['5m', '15m', '1h'],
    })
    expect(confluence.timeframes).toEqual([
      {
        timeframe: '1m',
        direction: 'down',
        strength: 77.02,
        rsi: 48.32,
        macd: -13.557453,
        volatility: 0.4674,
        latestAt: Date.parse('2026-10-20T09:44:00Z'),
      },
    ])
    expect(confluence.riskFlags.map(riskFlagText)).toEqual(['缺少周期：5m、15m、1h'])
    expect(riskFlagText('5m:OVERBOUGHT')).toBe('5m 超买（RSI ≥ 70）')
    expect(riskFlagText('LOW_CONFIDENCE')).toBe('共振置信度低于 45')
    expect(riskFlagText('SOMETHING_NEW')).toBe('SOMETHING_NEW')
  })

  it('reads the whole risk decision, its gate included — never a gate it was not told', () => {
    const risk = riskDecisionFrom(analysisCapture('risk'))
    expect(risk).toMatchObject({ status: 'BLOCKED', level: 'CRITICAL', action: 'NO_TRADE', side: 'FLAT' })
    expect(risk.gate).toEqual({
      status: 'WARN',
      allowed: true,
      primaryReason: 'CORRELATION_STRESS_MULTIPLIER',
      reasons: ['CORRELATION_STRESS_MULTIPLIER'],
      evaluatedAt: Date.parse('2026-10-21T03:40:06.942Z'),
    })
    expect(risk.profile.riskPct).toBe(1)
    expect(risk.portfolio).toMatchObject({ projectedExposurePct: 0, warnPct: 50, limitPct: 65, valueAtRisk95: 0 })
    expect(risk.config).toEqual({ version: 'risk-default', source: 'DEFAULTS', provider: 'CONFIG_FALLBACK' })
    expect(risk.account).toEqual({
      connected: false,
      provider: 'CONFIG_FALLBACK',
      reason: 'external-account-adapter-not-configured',
    })
    expect(riskDecisionFrom({ decisionStatus: 'READY' }).gate.status).toBeUndefined()
    expect(riskDecisionFrom({ preTradeGate: { status: 'MAYBE' } }).gate.status).toBeUndefined()
    expect(
      riskDecisionFrom({ portfolioRisk: { gateStatus: 'BLOCK', gateReasons: ['EXPOSURE_LIMIT_EXCEEDED'] } }).gate,
    ).toMatchObject({
      status: 'BLOCK',
      reasons: ['EXPOSURE_LIMIT_EXCEEDED'],
    })
  })

  it('says reason codes in words, keeping their detail', () => {
    expect(reasonText('CONFLUENCE_NOT_ACTIONABLE=INSUFFICIENT_DATA')).toBe('多周期共振不可执行（INSUFFICIENT_DATA）')
    expect(reasonText('VAR_EXCEEDS_RISK_BUDGET')).toBe('VaR 超过风险预算')
    expect(reasonText('ORDER_BELOW_PRECISION')).toBe('建议订单低于精度下限')
    expect(reasonText('UNHEARD_OF')).toBe('UNHEARD_OF')
  })

  it('keeps an explicit unknown gate, null position measurements and a genuine zero distinct', () => {
    const wire = riskWithUnknownPosition()
    const unknown = riskDecisionFrom(wire)
    expect(unknown).toMatchObject({ status: 'WATCH_ONLY', action: 'NO_TRADE', marketDirection: 'up', confidence: 82.6 })
    expect(unknown.gate).toMatchObject({
      status: 'UNKNOWN',
      allowed: false,
      primaryReason: 'ACCOUNT_POSITION_UNKNOWN',
      reasons: ['ACCOUNT_POSITION_UNKNOWN'],
    })
    expect(unknown.portfolio).toEqual({
      currentExposurePct: undefined,
      projectedExposurePct: undefined,
      warnPct: 50,
      limitPct: 65,
      valueAtRisk95: undefined,
      expectedShortfall95: undefined,
      correlationMultiplier: 1,
    })
    expect(unknown.profile).toMatchObject({ accountEquity: undefined, riskAmount: undefined, maxNotional: undefined })
    expect(unknown.profile.riskPct).toBe(1)
    expect(riskDecisionFrom({ portfolioRisk: wire.portfolioRisk }).gate.status).toBe('UNKNOWN')
    const known = riskDecisionFrom(riskWithKnownPosition())
    expect(known.gate).toMatchObject({ status: 'PASS', allowed: true })
    expect(known.portfolio.currentExposurePct).toBe(0)
  })
})

describe('the model responses', () => {
  it('refuses a model response without a list of records, and keeps an empty list [D-A7-33] [D-A7-28→M60]', () => {
    for (const bad of [
      null,
      [],
      {},
      { items: null },
      { items: {} },
      { items: [null] },
      { items: ['signal'] },
      { items: [false] },
    ]) {
      expect(() => modelItemsOf(bad)).toThrow(TypeError)
    }
    expect(modelItemsOf({ items: [], gate: { status: 'PASS' } })).toEqual({
      fields: { items: [], gate: { status: 'PASS' } },
      items: [],
    })
  })

  it('lists signals oldest first, holds included', () => {
    const timeline = signalTimelineFrom({
      timeframe: '1m',
      effectiveModel: 'rule-baseline',
      items: [
        { ts: '2026-10-20T09:46:00', signal: 'SELL', score: 0.2 },
        { ts: '2026-10-20T09:44:00', signal: 'hold', score: 0.49 },
        { ts: '2026-10-20T09:45:00', signal: 'BUY', score: '0.8' },
        { signal: 'BUY' },
        { ts: '2026-10-20T09:47:00', signal: 'MAYBE' },
      ],
    })
    expect(timeline.model).toBe('rule-baseline')
    expect(timeline.signals.map((signal) => [signal.side, signal.score])).toEqual([
      ['HOLD', 0.49],
      ['BUY', 0.8],
      ['SELL', 0.2],
    ])
  })

  it('reads drift by the backend’s own states, oldest first, keeping a zero score', () => {
    const drift = driftFrom({
      items: [
        { ts: '2026-10-20T10:00:00', drift_score: 0, status: 'STABLE' },
        { ts: '2026-10-20T09:00:00', driftScore: 0.7, status: 'alert' },
        { ts: '2026-10-20T08:00:00', drift_score: 0.4, status: 'NORMAL' },
      ],
    })
    expect(drift.map((reading) => [reading.score, reading.status])).toEqual([
      [0.4, undefined],
      [0.7, 'ALERT'],
      [0, 'STABLE'],
    ])
  })

  it('reads the thresholds the drift states were judged by, and none when the backend does not give both [FR-04→M96]', () => {
    expect(driftReportFrom({ items: [], thresholds: { warn: 1.5, alert: 2.5, windowMinutes: 60 } }).thresholds).toEqual(
      {
        warn: 1.5,
        alert: 2.5,
        windowMinutes: 60,
      },
    )
    expect(driftReportFrom({ items: [], thresholds: { warn: 1.5 } }).thresholds).toBeUndefined()
    expect(driftReportFrom({ items: [] }).thresholds).toBeUndefined()
  })

  it('reads outcome rates as shares and the window from the rows, not the summary’s 0', () => {
    const outcomes = outcomesFrom(analysisCapture('outcomes'))
    expect(outcomes).toMatchObject({
      pathType: 'ACTIVE',
      sampleCount: 3,
      observedCount: 3,
      hitCount: 1,
      missCount: 2,
      neutralCount: 0,
      coverage: 1,
      // Written as a literal 0 by the backend, never measured.
      syntheticExposure: undefined,
      metricScope: 'OBSERVED_OUTCOME',
      provenance: 'CLICKHOUSE_ADS_SIGNAL_OUTCOME_EVAL_1M',
    })
    expect(outcomes.hitRate).toBeCloseTo(1 / 3, 8)
    expect(outcomes.horizon).toEqual({ kind: 'several', minutes: [5, 15, 60] })
    expect(outcomesFrom({ items: [{ horizon_minutes: 5 }] }).horizon).toEqual({ kind: 'one', minutes: 5 })
    expect(outcomesFrom({ items: [] }).horizon).toEqual({ kind: 'unknown' })
    expect(outcomesFrom({ items: [], sampleCount: 2, avgMaxAdverseExcursionBps: -3 }).avgMaxAdverseBps).toBe(0)
  })

  it('reads the zeros the backend writes for an empty sample as unknown, not as measured', () => {
    const empty = outcomesFrom({
      items: [],
      sampleCount: 0,
      hitRate: 0,
      outcomeCoverage: 0,
      avgReturnBps: 0,
      avgAlignedReturnBps: 0,
      avgMaxAdverseExcursionBps: 0,
      syntheticExposure: 0,
    })
    expect(empty).toMatchObject({
      sampleCount: 0,
      hitRate: undefined,
      coverage: undefined,
      avgReturnBps: undefined,
      avgAlignedReturnBps: undefined,
      avgMaxAdverseBps: undefined,
      syntheticExposure: undefined,
    })
  })

  it('reads the governance decision', () => {
    expect(governanceDecisionFrom(analysisCapture('governance'))).toMatchObject({
      status: 'ROLLBACK_TO_CHAMPION',
      action: 'KEEP_OR_RESTORE_CHAMPION',
      selectedModel: 'rule-baseline',
      champion: 'rule-baseline',
      challenger: 'linear-candidate',
      rollbackRecommended: true,
    })
    expect(governanceDecisionFrom({}).status).toBeUndefined()
  })
})

describe('the market context', () => {
  it('reads a correlation matrix only when it matches its labels', () => {
    expect(correlationFrom(analysisCapture('correlation'))).toMatchObject({ labels: ['BTC', 'ETH', 'SOL'] })
    expect(
      correlationFrom({
        symbols: ['A', 'B'],
        matrix: [
          [1, null],
          [2, 1],
        ],
      }).matrix,
    ).toEqual([
      [1, undefined],
      [undefined, 1],
    ])
    expect(() => correlationFrom({ symbols: ['A', 'B'], matrix: [[1, 0.5]] })).toThrow(TypeError)
    expect(() => correlationFrom({ symbols: ['A', 'B'], matrix: [[1], [1]] })).toThrow(TypeError)
  })

  it('keeps the label coverage and evidence score of the flow [D-A7-13→M60]', () => {
    const flow = exchangeFlowFrom(analysisCapture('flow'))
    expect(flow).toMatchObject({
      status: 'NO_DATA',
      recentHours: 72,
      netflowUsd: 0,
      whaleCount: 0,
      labelCoverage: 0,
      evidenceScore: 0,
      evidenceGrade: 'INSUFFICIENT_EVIDENCE',
      source: 'ads_onchain_exchange_flow_1h',
      windows: [],
    })
    expect(flow.evidenceReasons).toContain('LOW_LABEL_COVERAGE')
    const busy = exchangeFlowFrom({
      summary: { status: 'READY', netflowUsd: 1_250_000, whale_count: 1, latestSignal: 'EXCHANGE_INFLOW' },
      labelCoverage: { label_coverage: 0.83 },
      evidenceScore: { score: 87.65, grade: 'STRONG' },
      items: [
        { window_start: '2026-10-21T01:00:00', netflow_usd: 1, confidence: 0.5 },
        { windowStart: '2026-10-21T02:00:00', netflowUsd: -1, topChain: 'eth' },
      ],
    })
    expect(busy).toMatchObject({ netflowUsd: 1_250_000, whaleCount: 1, labelCoverage: 0.83, evidenceScore: 87.65 })
    expect(busy.windows.map((window) => window.chain)).toEqual(['eth', undefined])
  })

  it('reads an attribution, refusing one that names no run', () => {
    const attribution = attributionFrom({
      runId: 'run-1',
      totalReturn: 12.5,
      maxDrawdown: 3.2,
      winRate: 60,
      tradeCount: 5,
      pnlStats: { min: -10, p50: 2, p90: 8, max: 20 },
      profitBySignal: [{ signal: 'SELL', count: 5, profit: 125, winRate: 60 }, { count: 1 }],
    })
    expect(attribution).toMatchObject({ runId: 'run-1', totalReturn: 12.5, winRate: 60, pnl: { p90: 8 } })
    expect(attribution.bySignal).toEqual([{ signal: 'SELL', count: 5, profit: 125, winRate: 60 }])
    expect(() => attributionFrom({ totalReturn: 1 })).toThrow(TypeError)
  })
})

describe('the decision-quality KPIs', () => {
  it('reads every report afresh, numbers given as text included, with hold as the older name of unsure [D-A7-08] [D-A7-09] [D-A7-11]', () => {
    const first = decisionQualityFrom({
      totalDecisions: '4',
      holdCount: 2,
      paperTradingSignalCount: 5,
      decisionQualitySourceBreakdown: [
        { decisionSource: 'AGENT_CHAT', suggestionCount: '3', outcomeLinkedRate: '0.5' },
      ],
    })
    const second = decisionQualityFrom({ totalDecisions: 1 })
    expect(first.figure('totalDecisions')).toBe(4)
    expect(first.figure('unsureCount')).toBe(2)
    expect(first.sources[0]).toMatchObject({ source: 'AGENT_CHAT', suggestionCount: 3, outcomeLinkedRate: 0.5 })
    expect(second.figure('totalDecisions')).toBe(1)
    expect(second.figure('paperTradingSignalCount')).toBeUndefined()
    expect(second.sources).toEqual([])
  })

  it('keeps a zero threshold as zero [D-A7-10]', () => {
    expect(
      decisionQualityFrom({ decisionQualityMaxSyntheticOutcomeRate: 0 }).figure(
        'decisionQualityMaxSyntheticOutcomeRate',
      ),
    ).toBe(0)
  })

  it('reads anything that is not a number as unknown, not as zero [D-A7-12→M60]', () => {
    for (const value of [true, false, [], {}, Number.POSITIVE_INFINITY, Number.NaN, 'not-a-number']) {
      const quality = decisionQualityFrom({
        totalDecisions: value,
        decisionQualitySourceBreakdown: [{ suggestionCount: value }],
      })
      expect(quality.figure('totalDecisions')).toBeUndefined()
      expect(quality.sources[0]?.suggestionCount).toBeUndefined()
    }
  })

  it('tells an unavailable fixed-horizon replay, one without samples, and its figures apart [D-A7-24] [D-A7-25]', () => {
    expect(
      decisionQualityFrom({
        paperTradingFixedHorizonReadinessStatus: 'UNAVAILABLE',
        paperTradingFixedHorizonReadinessReason: 'fixed_horizon_read_model_unavailable',
      }).fixedHorizon,
    ).toEqual({ state: 'unavailable', reason: 'fixed_horizon_read_model_unavailable' })
    expect(decisionQualityFrom({ paperTradingFixedHorizonOutcomeCount: 0 }).fixedHorizon).toEqual({
      state: 'no-sample',
    })
    expect(decisionQualityFrom({}).fixedHorizon).toEqual({ state: 'no-sample' })
    expect(
      decisionQualityFrom({
        paperTradingFixedHorizonOutcomeCount: 2,
        paperTradingFixedHorizonHitRate: 0.5,
        paperTradingFixedHorizonAvgMaeBps: -1,
      }).fixedHorizon,
    ).toMatchObject({ state: 'ready', count: 2, hitRate: 0.5, avgMaeBps: 0 })
  })

  it('turns the page’s timeframe into the KPI’s minutes', () => {
    expect([
      minutesOfTimeframe('1m'),
      minutesOfTimeframe('15m'),
      minutesOfTimeframe('1h'),
      minutesOfTimeframe('1d'),
    ]).toEqual([1, 15, 60, 1440])
    expect(minutesOfTimeframe('soon')).toBeUndefined()
  })
})
