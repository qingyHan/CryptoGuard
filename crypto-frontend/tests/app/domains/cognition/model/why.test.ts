import { describe, expect, it } from 'vitest'

import { whyReportOf } from '@/domains/cognition/api/dto'
import { auditExtraOf, decisionTraceIdOf, feedbackBodyOf, utcWallClock } from '@/domains/cognition/model/audit'
import {
  businessTimeOf,
  byBusinessTime,
  byRelevance,
  caseOutcomeOf,
  caseOutcomeText,
  caseSimilarityOf,
  collectionSummary,
  collectionText,
  evidenceLineOf,
  marketLocationOf,
  modelPredictionOf,
  momentOf,
  narrativeOf,
  type EvidenceNode,
} from '@/domains/cognition/model/why'
import { sample, type SampleName } from '@test/fixtures/samples'

function dataOf(name: SampleName): unknown {
  const { body } = sample(name)
  return typeof body === 'object' && body !== null && 'data' in body ? body.data : body
}

const NO_ORIGIN = { source: undefined, fallbackReason: undefined }

/** Who produced the sample's answer, as the client reads it from the envelope. */
function originOf(name: SampleName): { source: string | undefined; fallbackReason: string | undefined } {
  const { body } = sample(name)
  const text = (key: string): string | undefined => {
    if (typeof body !== 'object' || body === null || !(key in body)) return undefined
    const value: unknown = Reflect.get(body, key)
    return typeof value === 'string' ? value : undefined
  }
  return { source: text('source'), fallbackReason: text('fallbackReason') }
}

const reportOf = (name: SampleName) => whyReportOf(dataOf(name), originOf(name))

const node = (nodeType: string, payload: unknown, extra: Partial<EvidenceNode> = {}): EvidenceNode => ({
  nodeId: `${nodeType.toLowerCase()}-1`,
  nodeType,
  payload,
  readable: true,
  relevance: undefined,
  provenance: 'DERIVED',
  ...extra,
})

const sidecar = () => reportOf('cognition/why.sidecar')

describe('the Why report', () => {
  it('reads the backend’s snake_case names and the JSON text of each payload [C-C7-71]', () => {
    const report = sidecar()
    expect(report.drivers).toEqual([
      { claim: '现货买盘在 3 分钟内集中成交', evidenceIds: ['kline-SOL-USDT-15', 'trades-SOL-15'], confidence: 0.72 },
    ])
    expect(report.counterEvidence[0]?.evidenceIds).toEqual(['prediction-SOL-15'])
    expect(report.analogies).toEqual([
      { caseId: 'case-2026-09-01-SOL', similarity: 0.23, outcome: { kind: 'value', ratio: -0.012 } },
    ])
    expect(report).toMatchObject({
      model: 'deepseek-chat',
      executionPath: 'SIDECAR',
      degradedReason: undefined,
      latencyMs: 6420,
      tokensIn: 5120,
      tokensOut: 840,
      correlationId: 'why-alert-1792491908099-27847aba',
    })
    const kline = report.nodes.find((each) => each.nodeType === 'KLINE_SNAPSHOT')
    expect(kline).toMatchObject({ readable: true, relevance: 0.9, provenance: 'OBSERVED' })
    expect(Array.isArray(kline?.payload)).toBe(true)
    expect(report.nodes.find((each) => each.nodeType === 'FEATURE')?.provenance).toBe('UNKNOWN')
  })

  it('does not present the fallback’s zero latency and tokens as measured [C-W7-23]', () => {
    const report = reportOf('cognition/why.fallback')
    expect(report).toMatchObject({
      executionPath: 'DETERMINISTIC_FALLBACK',
      model: 'local_template_fallback',
      latencyMs: undefined,
      tokensIn: undefined,
      tokensOut: undefined,
      degradedReason: 'Python sidecar failure: CognitionPyException',
    })
    expect(report.drivers).toEqual([])
    expect(report.nodes).toHaveLength(4)
  })

  it('keeps a node whose payload cannot be read, saying so, and refuses a report without its lists right', () => {
    const report = whyReportOf(
      {
        summary: 's',
        nodes: [{ nodeId: 'n', nodeType: 'FEATURE', payload: '{oops' }, { nodeType: 'X' }],
      },
      NO_ORIGIN,
    )
    expect(report.nodes).toEqual([
      {
        nodeId: 'n',
        nodeType: 'FEATURE',
        payload: undefined,
        readable: false,
        relevance: undefined,
        provenance: 'UNKNOWN',
      },
    ])
    expect(evidenceLineOf(report.nodes[0] ?? node('X', null))).toBe('载荷数据解析错误')
    expect(() => whyReportOf({ drivers: [] }, NO_ORIGIN)).toThrow(TypeError)
    expect(() => whyReportOf({ summary: 's', drivers: 'many' }, NO_ORIGIN)).toThrow(TypeError)
    expect(() => whyReportOf({ summary: 's', counterEvidence: [{ note: 'no claim' }] }, NO_ORIGIN)).toThrow(TypeError)
    expect(() => whyReportOf({ summary: 's', analogies: [{ case_id: 'c' }] }, NO_ORIGIN)).toThrow(TypeError)
  })

  it('takes who wrote the report from the envelope, not from the deprecated copies in data [FR-37→M92]', () => {
    const report = whyReportOf(dataOf('cognition/why.fallback'), NO_ORIGIN)
    expect(report).toMatchObject({ executionPath: undefined, degradedReason: undefined })
    // Unknown path: the zero measurements are neither measured nor unmeasured, just not given.
    expect(report.latencyMs).toBeUndefined()
  })

  it('cites any node id, colons and dots included, and marks one it does not have', () => {
    expect(
      narrativeOf(
        '看 [brief:alert-1:0:query_alerts] 与 [k.v-1] 及 [missing]。',
        new Set(['brief:alert-1:0:query_alerts', 'k.v-1']),
      ),
    ).toEqual([
      { kind: 'text', text: '看 ' },
      { kind: 'cite', nodeId: 'brief:alert-1:0:query_alerts', known: true },
      { kind: 'text', text: ' 与 ' },
      { kind: 'cite', nodeId: 'k.v-1', known: true },
      { kind: 'text', text: ' 及 ' },
      { kind: 'cite', nodeId: 'missing', known: false },
      { kind: 'text', text: '。' },
    ])
  })
})

describe('evidence collection', () => {
  it('counts failed and unreported channels apart from empty and returned ones [C-W7-01]', () => {
    expect(
      collectionSummary({ KLINE_SNAPSHOT: 'RETURNED', CASE_HISTORY: 'EMPTY', ORDERBOOK_SNAPSHOT: 'UNAVAILABLE' }),
    ).toEqual({
      missing: 6,
      text: '证据收集：6 路不可用或状态未知',
    })
    const all = Object.fromEntries(
      [
        'KLINE_SNAPSHOT',
        'ORDERBOOK_SNAPSHOT',
        'TRADE_BURST',
        'ON_CHAIN_EVENT',
        'FEATURE',
        'CASE_HISTORY',
        'MODEL_PREDICTION',
        'PRICE_ANOMALY',
      ].map((channel) => [channel, 'EMPTY']),
    )
    expect(collectionSummary(all).text).toBe('证据收集：查询已完成')
    expect([
      collectionText('TIMEOUT'),
      collectionText('BUSY'),
      collectionText(undefined),
      collectionText('WHAT'),
    ]).toEqual(['查询超时', '查询资源繁忙', '收集状态未知', '收集状态未知'])
  })
})

describe('business time and the market moment', () => {
  it('reads each kind’s own time field, zone-less text as UTC, and never the creation time', () => {
    expect(momentOf('2026-10-21 03:38:00')).toBe(Date.parse('2026-10-21T03:38:00Z'))
    expect(momentOf(1_792_553_720)).toBe(1_792_553_720_000)
    expect(momentOf('later')).toBeUndefined()
    expect(businessTimeOf(node('MARKET_EVENT', { triggerTime: '2026-10-21T03:35:26' }))).toEqual({
      label: '事件时间',
      start: Date.parse('2026-10-21T03:35:26Z'),
      end: Date.parse('2026-10-21T03:35:26Z'),
    })
    expect(
      businessTimeOf(
        node('KLINE_SNAPSHOT', [{ openTime: '2026-10-21 03:34:00' }, { openTime: '2026-10-21 03:33:00' }]),
      ),
    ).toMatchObject({
      label: 'K 线开盘时间',
      start: Date.parse('2026-10-21T03:33:00Z'),
      end: Date.parse('2026-10-21T03:34:00Z'),
    })
    expect(
      businessTimeOf(
        node('KLINE_SNAPSHOT', [{ openTime: '2026-10-21 03:34:00' }, { createdAt: '2026-10-21 03:40:00' }]),
      ),
    ).toBeUndefined()
    expect(businessTimeOf(node('FEATURE', { createdAt: '2026-10-21T03:40:00Z' }))).toBeUndefined()
    expect(businessTimeOf(node('MACRO_CLOCK', { ts: '2026-10-21T03:40:00Z' }))).toBeUndefined()
  })

  it('points a past case at its own pair and trigger time, never the alert’s [C-W7-02] [C-W7-03→M58]', () => {
    expect(
      marketLocationOf(node('CASE_HISTORY', { symbol: 'eth_usdt', trigger_time: '2026-09-01 08:00:00' }), 'SOL-USDT'),
    ).toEqual({
      symbol: 'ETH-USDT',
      at: Date.parse('2026-09-01T08:00:00Z'),
    })
    expect(marketLocationOf(node('CASE_HISTORY', { trigger_time: '2026-09-01 08:00:00' }), 'SOL-USDT')).toBeUndefined()
    expect(marketLocationOf(node('CASE_HISTORY', { symbol: 'SOL-USDT' }), 'SOL-USDT')).toBeUndefined()
    expect(marketLocationOf(node('FEATURE', { ts: '2026-10-21T03:35:00' }), 'SOL-USDT')).toEqual({
      symbol: 'SOL-USDT',
      at: Date.parse('2026-10-21T03:35:00Z'),
    })
    expect(
      marketLocationOf(
        node('TRADE_BURST', [
          { s: 'SOL-USDT', T: 1 },
          { s: 'BTC-USDT', T: 2 },
        ]),
        'SOL-USDT',
      ),
    ).toBeUndefined()
    expect(marketLocationOf(node('FEATURE', { ts: '2026-10-21T03:35:00' }), undefined)).toBeUndefined()
  })

  it('lists evidence by business time with the unknown last, without calling it causal [C-W7-04]', () => {
    const nodes = [
      node('FEATURE', { rsi: 1 }, { nodeId: 'no-time', relevance: 0.9 }),
      node('MARKET_EVENT', { triggerTime: '2026-10-21T03:35:26' }, { nodeId: 'later' }),
      node('MODEL_PREDICTION', { ts: '2026-10-21T03:30:00Z' }, { nodeId: 'earlier' }),
    ]
    expect(byBusinessTime(nodes).map((entry) => entry.node.nodeId)).toEqual(['earlier', 'later', 'no-time'])
    expect(byRelevance(nodes).map((each) => each.nodeId)).toEqual(['no-time', 'later', 'earlier'])
  })
})

describe('cases and models', () => {
  it('takes a case’s similarity only from its payload, 0–1 [C-W7-05] [C-W7-22]', () => {
    expect([0.23, 0, 1].map((similarity) => caseSimilarityOf({ similarity }))).toEqual([0.23, 0, 1])
    expect([1.2, -0.1, '0.5x', null].map((similarity) => caseSimilarityOf({ similarity }))).toEqual([
      undefined,
      undefined,
      undefined,
      undefined,
    ])
    expect(evidenceLineOf(node('CASE_HISTORY', { similarity: 0.23 }))).toContain('L2 距离映射分数 0.2300（不是胜率）')
    expect(evidenceLineOf(node('CASE_HISTORY', { similarity: 0 }))).toContain('0.0000')
    const unknown = evidenceLineOf(node('CASE_HISTORY', { relevance: 0.7 }))
    expect(unknown).toContain('相似度未知')
    expect(unknown).not.toMatch(/余弦相似度|相似度 70%/)
  })

  it('renders a case’s outcome as a ratio, and never makes one up or falls back to an older field [C-W7-20] [C-W7-21]', () => {
    expect(caseOutcomeText(caseOutcomeOf({ post_return_30m: 0.02 }))).toBe('+2.00%')
    expect(caseOutcomeText(caseOutcomeOf({ post_return_30m: 1.5 }))).toBe('+150.00%')
    expect(caseOutcomeText(caseOutcomeOf({ post_return_30m: -0.012 }))).toBe('−1.20%')
    for (const value of [null, '', false, -1.1, Number.POSITIVE_INFINITY]) {
      expect(
        caseOutcomeText(caseOutcomeOf({ post_return_30m: value, postOutcomePct: 0.5, outcome_status: 'MATURED' })),
      ).toBe('结果缺失')
    }
    expect(caseOutcomeOf({ postOutcomePct: 0.5 })).toEqual({ kind: 'missing' })
    expect(caseOutcomeOf({ post_outcome_pct: 0.5, outcome_status: 'matured' })).toEqual({ kind: 'value', ratio: 0.5 })
    expect(caseOutcomeText(caseOutcomeOf({ status: 'WAITING_DATA' }))).toBe('待结算')
    expect(caseOutcomeText(caseOutcomeOf({ outcomeStatus: 'FAILED' }))).toBe('不可用')
  })

  it('reads a model’s signal by the backend’s contract, never promoting the old direction or confidence [C-W7-06] [C-W7-23] [C-W7-24]', () => {
    const payload = {
      model_name: 'rule-baseline',
      signal: 'hold',
      score: 0.482918,
      direction: 'DOWN',
      confidence: 0.5,
      model_version: 'v1',
    }
    expect(modelPredictionOf(payload)).toEqual({
      model: 'rule-baseline',
      direction: '观望',
      score: '0.482918',
      semantics: '分数语义未声明，不解释为概率',
      at: undefined,
      version: 'v1',
    })
    const line = evidenceLineOf(node('MODEL_PREDICTION', payload))
    expect(line).toBe('模型信号：rule-baseline；观望；记录分数 0.482918；分数语义未声明，不解释为概率')
    expect(line).not.toMatch(/置信度|RandomForest|预期空间|看跌/)
    expect(
      modelPredictionOf({ signal: 'SELL', score: 2, score_semantics: 'uncalibrated_direction_score' }),
    ).toMatchObject({
      model: '模型身份未提供',
      direction: '看跌',
      score: '—',
      semantics: '未校准方向分数，不是胜率',
      version: '未提供',
    })
    expect(modelPredictionOf('nonsense').direction).toBe('方向未知')
  })

  it('summarises every kind of evidence in a line', () => {
    expect(evidenceLineOf(node('MARKET_EVENT', { message: '巨鲸' }))).toBe('市场事件：巨鲸')
    expect(evidenceLineOf(node('MARKET_EVENT', {}))).toBe('市场事件：检测到异动')
    expect(evidenceLineOf(node('KLINE_SNAPSHOT', [{ close: 100 }, { close: 101 }]))).toBe(
      'K 线价格区间浮动：±1.00%（样本数：2）',
    )
    expect(evidenceLineOf(node('KLINE_SNAPSHOT', [{ open: 1 }]))).toBe('K 线：样本缺少收盘价')
    expect(evidenceLineOf(node('TRADE_BURST', [{}, {}]))).toBe('秒级爆量成交：突发成交 2 笔')
    expect(evidenceLineOf(node('ON_CHAIN_EVENT', [{}]))).toBe('链上转移：1 笔巨鲸钱包划转')
    expect(evidenceLineOf(node('FEATURE', { rsi: 1, macd: 2 }))).toBe('量化特征：2 项字段')
  })
})

describe('the audit trail', () => {
  const subject = {
    alertId: 'alert-1792491908099-27847aba',
    symbol: 'SOL-USDT',
    triggeredAt: Date.parse('2026-10-21T03:35:26Z'),
    openedAt: Date.parse('2026-10-21T04:00:00Z'),
    briefEvidenceIds: ['brief:1'],
  }

  it('names the alert by its business id and lists the evidence in relevance order with its provenance counts [C-W7-14→M58]', () => {
    expect(auditExtraOf(subject, sidecar())).toEqual({
      traceId: 'why-alert-1792491908099-27847aba',
      decisionTraceId: 'alert:alert-1792491908099-27847aba',
      decisionTriggerTimestamp: Date.parse('2026-10-21T03:35:26Z'),
      model: 'deepseek-chat',
      evidenceCount: 8,
      observedCount: 3,
      derivedCount: 3,
      syntheticCount: 1,
      unknownCount: 1,
      nodeIds: [
        'trigger-alert-1792491908099-27847aba',
        'kline-SOL-USDT-15',
        'trades-SOL-15',
        'prediction-SOL-15',
        'onchain:SOL:15',
        'case-2026-09-01-SOL',
        'feature-SOL-15',
        'orderbook-SOL-15',
      ],
      briefEvidenceNodeIds: ['brief:1'],
    })
    expect(auditExtraOf({ ...subject, triggeredAt: undefined }, undefined)).toMatchObject({
      traceId: null,
      model: null,
      evidenceCount: null,
      decisionTriggerTimestamp: subject.openedAt,
      nodeIds: [],
    })
    expect(decisionTraceIdOf('a b/c')).toBe('alert:a_b_c')
  })

  it('sends a verdict with UTC wall-clock times, the rationale trimmed to 200 characters [C-W7-13]', () => {
    expect(utcWallClock(Date.parse('2026-10-21T03:35:26.900Z'))).toBe('2026-10-21T03:35:26')
    expect(feedbackBodyOf(subject, 'REJECT', `  ${'理'.repeat(250)}  `, Date.parse('2026-10-21T04:01:00Z'))).toEqual({
      alertId: 'alert-1792491908099-27847aba',
      symbol: 'SOL-USDT',
      alertTime: '2026-10-21T03:35:26',
      readTime: '2026-10-21T04:00:00',
      decisionTime: '2026-10-21T04:01:00',
      decisionAction: 'REJECT',
      userFeedback: '理'.repeat(200),
    })
    expect(feedbackBodyOf({ ...subject, triggeredAt: undefined }, 'UNSURE', '', 0).alertTime).toBeUndefined()
  })
})
