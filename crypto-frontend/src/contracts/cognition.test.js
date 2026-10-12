import { describe, expect, it } from 'vitest'
import {
  parseCaseSimilarity,
  parseCaseOutcome,
  parseEvidenceMarketLocation,
  parseEvidenceTime,
  parseModelPredictionEvidence,
  parseReplaySandboxResponse
} from './cognition'

describe('case outcome units and maturity', () => {
  it.each(['PENDING', 'WAITING_DATA', 'FAILED', 'UNAVAILABLE'])(
    'does not expose an unsettled or failed %s return',
    (status) => {
      expect(parseCaseOutcome({ status, post_return_30m: 0.02 }).value).toBeNull()
    }
  )
  it('only accepts matured legacy outcomes and never overrides a missing canonical fact', () => {
    expect(parseCaseOutcome({ postOutcomePct: 0.02 }).value).toBeNull()
    expect(parseCaseOutcome({ postOutcomePct: 0.02, outcomeStatus: 'MATURED' }).value).toBe(0.02)
    expect(
      parseCaseOutcome({ post_return_30m: null, postOutcomePct: 0.02, outcomeStatus: 'MATURED' })
        .value
    ).toBeNull()
  })
})

describe('evidence market location', () => {
  it('rejects mixed-symbol collections rather than routing them to the current alert', () => {
    expect(
      parseEvidenceMarketLocation(
        {
          nodeType: 'TRADE_BURST',
          payload: [
            { s: 'ETHUSDT', T: 1789800000000 },
            { s: 'BTCUSDT', T: 1789800001000 }
          ]
        },
        'SOL-USDT'
      )
    ).toBeNull()
  })
  it('uses the known trigger symbol only for same-investigation evidence with its own time', () => {
    expect(
      parseEvidenceMarketLocation(
        { nodeType: 'FEATURE', payload: { ts: '2026-09-18T10:00:00Z' } },
        'BTC-USDT'
      )
    ).toEqual({
      symbol: 'BTC-USDT',
      timestamp: Date.parse('2026-09-18T10:00:00Z')
    })
    expect(parseEvidenceMarketLocation({ nodeType: 'FEATURE', payload: {} }, 'BTC-USDT')).toBeNull()
  })
})

describe('evidence business time', () => {
  const node = (nodeType, payload) => ({ nodeType, payload, createdAt: '2026-09-19T12:00:00Z' })
  it.each([
    ['MARKET_EVENT', { triggerTime: '2026-09-18T10:00:00' }],
    ['CASE_HISTORY', { trigger_time: '2026-09-18T10:00:00' }],
    ['MODEL_PREDICTION', { ts: '2026-09-18T10:00:00Z' }],
    ['FEATURE', { ts: [2026, 9, 18, 10, 0, 0] }],
    ['ORDERBOOK_SNAPSHOT', { observedAt: '2026-09-18T10:00:00Z' }]
  ])('uses source time for %s, never construction time', (type, payload) => {
    expect(parseEvidenceTime(node(type, JSON.stringify(payload))).start).toBe(
      Date.parse('2026-09-18T10:00:00Z')
    )
  })
  it.each([
    ['KLINE_SNAPSHOT', 'openTime'],
    ['TRADE_BURST', 'T'],
    ['ON_CHAIN_EVENT', 'blockTime'],
    ['PRICE_ANOMALY', 'timestamp']
  ])('preserves the full %s range independent of input ordering', (type, field) => {
    const start = Date.parse('2026-09-18T10:00:00Z')
    const end = start + 60000
    expect(parseEvidenceTime(node(type, [{ [field]: end }, { [field]: start }]))).toMatchObject({
      start,
      end
    })
    expect(parseEvidenceTime(node(type, [{ [field]: end }, {}])).start).toBeNull()
  })
  it.each([null, {}, '{bad', { observedAt: null, timestamp: 1789800000000 }])(
    'does not infer event time from missing or receive-only depth %j',
    (payload) => {
      expect(parseEvidenceTime(node('ORDERBOOK_SNAPSHOT', payload)).start).toBeNull()
    }
  )
})

describe('case similarity contract', () => {
  it.each([null, [], {}, { similarity: true }, { similarity: ' ' }, { similarity: '0.3invalid' }])(
    'rejects missing or invalid payload %j',
    (payload) => {
      expect(parseCaseSimilarity(payload)).toBeNull()
    }
  )
  it('accepts an explicit numeric score without using relevanceScore', () => {
    expect(parseCaseSimilarity({ similarity: '0.23', relevanceScore: 0.9 })).toBe(0.23)
    expect(parseCaseSimilarity({ relevanceScore: 0.9 })).toBeNull()
  })
})

const replay = () => ({
  symbol: 'BTC-USDT',
  targetTime: '2026-01-01T00:00:00Z',
  timestamps: ['2026-01-01T00:00:00Z'],
  realPrices: [100],
  counterfactualPrices: [99],
  realRsi: [50],
  counterfactualRsi: [49],
  narrative: 'Synthetic scenario, not causal proof',
  causalClaim: false
})

describe('replay time-series contract', () => {
  it('preserves aligned observations without coercion', () => {
    const data = replay()
    expect(parseReplaySandboxResponse({ code: 200, data })).toBe(data)
  })

  it.each(['realPrices', 'counterfactualPrices', 'realRsi', 'counterfactualRsi'])(
    'rejects misaligned or nonnumeric %s',
    (field) => {
      for (const invalid of [[], [null], ['0'], [NaN], [Infinity]]) {
        expect(() =>
          parseReplaySandboxResponse({ data: { ...replay(), [field]: invalid } })
        ).toThrow('反事实回放响应格式无效')
      }
    }
  )

  it('rejects invalid timestamp elements', () => {
    expect(() =>
      parseReplaySandboxResponse({ data: { ...replay(), timestamps: [null] } })
    ).toThrow()
  })
})

describe('model evidence fields', () => {
  it.each([null, '', ' ', true, false, '0.7invalid', [], {}, NaN, Infinity, -1, 2])(
    'does not coerce invalid score %j to a number',
    (score) => {
      expect(parseModelPredictionEvidence({ score }).scoreText).toBe('—')
    }
  )
  it.each([0, '0', '0.000000'])(
    'preserves valid zero %j without making it a probability',
    (score) => {
      expect(parseModelPredictionEvidence({ score, signal: 'SELL' })).toMatchObject({
        scoreText: '0.000000',
        label: '看跌 (SELL)',
        tone: 'down',
        scoreDescription: '分数语义未声明，不解释为概率'
      })
    }
  )
  it('only labels explicitly declared direction scores as uncalibrated', () => {
    expect(
      parseModelPredictionEvidence({ score_semantics: 'uncalibrated_direction_score' })
        .scoreDescription
    ).toBe('未校准方向分数，不是胜率')
  })
})
