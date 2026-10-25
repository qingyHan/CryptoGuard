import { describe, expect, it } from 'vitest'

import {
  advanced,
  holdingOf,
  newPaperDraft,
  paperAccountOf,
  paperFigures,
  paperProblems,
  paperSignalEvent,
} from '@/domains/execution'
import { debugBarBody, paperSnapshotFrom, paperStartBody } from '@/domains/execution/model/paper'
import { sample, type SampleName } from '@test/fixtures/samples'

const snapshotOf = (name: SampleName) => {
  const { body } = sample(name)
  if (typeof body !== 'object' || body === null || !('data' in body)) throw new TypeError(`${name} has no data.`)
  return paperSnapshotFrom(body.data)
}

/** An equity point holding `position` beside `cash`. */
const point = (at: number, cash: number | undefined, position: number) => ({
  at,
  equity: (cash ?? 0) + position,
  cash,
  position,
})

describe('paper trading · reading an account', () => {
  it('reads an account as the backend answers it, its result included', () => {
    const fed = snapshotOf('paper/fed.realtime')
    expect(fed).toMatchObject({
      accountId: 'e404eb26a93440fda2b49766920efd92',
      symbol: 'BTC-USDT',
      strategyType: 'MANUAL',
      advisoryOnly: true,
      initialCash: 50000,
      feedMode: 'REALTIME',
      interval: '1m',
      lastBarAt: 1_792_750_740_000,
      signal: 'HOLD',
      signalSource: 'SYSTEM',
      dataSource: 'REALTIME_KLINE',
      freshnessMs: 106_170,
      source: undefined,
    })
    expect(fed.result.equity).toHaveLength(1)
    expect(snapshotOf('paper/from-backtest').source).toEqual({
      runId: 'ec38359978774842b42aed75f317fb72',
      dataVersion: '22bb18953d2149bc',
      codeVersion: '1.0.0',
    })
  })

  it('refuses an answer without an account [D-P7-05]', () => {
    for (const data of [null, undefined, {}, { result: {} }, 'account']) {
      expect(() => paperSnapshotFrom(data)).toThrow('模拟盘账户响应格式无效')
    }
  })

  it('tells a feed that moved the account on from one the backend ignored', () => {
    const started = snapshotOf('paper/started')
    const fed = snapshotOf('paper/fed.realtime')
    const ignored = snapshotOf('paper/fed.ignored')
    expect(advanced(started, fed)).toBe(true)
    expect(advanced(fed, ignored)).toBe(false)
    expect(ignored.feedMode).toBeUndefined()
    expect(advanced(fed, snapshotOf('paper/fed.buy'))).toBe(true)
    expect(advanced(undefined, started)).toBe(false)
  })

  it('does not take an ignored feed for a move when what was known is older than the account', () => {
    const started = snapshotOf('paper/started')
    const ignored = snapshotOf('paper/fed.ignored')
    // Known: the account before its first bar (another tab fed it since). The ignored answer carries
    // the account's newer bar but none of the feed fields.
    expect(ignored.lastBarAt).toBeDefined()
    expect(ignored.signalSource).toBeUndefined()
    expect(ignored.dataSource).toBeUndefined()
    expect(advanced(started, ignored)).toBe(false)
    expect(advanced(undefined, ignored)).toBe(false)
    // A newer bar with the feed fields is a move.
    expect(advanced(started, { ...ignored, signalSource: 'MANUAL', dataSource: 'MANUAL' })).toBe(true)
    expect(advanced(started, { ...ignored, dataSource: 'REALTIME_KLINE' })).toBe(true)
  })
})

describe('paper trading · figures the backend gets wrong', () => {
  it('shows no return before the first bar, whatever the backend computed against 10,000', () => {
    const started = snapshotOf('paper/started')
    expect(started.result.totalReturnPct).toBe(400)
    expect(paperFigures(started)).toMatchObject({ totalReturnPct: undefined, finalCapital: undefined })
    expect(paperFigures(started)?.note).toContain('尚无 Bar')
  })

  it('counts the value held while holding: the backend counts cash only', () => {
    const holding = snapshotOf('paper/fed.holding')
    expect(holding.result).toMatchObject({ totalReturnPct: -95, finalCapital: 2500 })
    const figures = paperFigures(holding)
    expect(figures?.totalReturnPct).toBeCloseTo(0.7876, 3)
    expect(figures?.finalCapital).toBeCloseTo(50_393.82, 2)
    expect(figures?.note).toContain('持仓中')
    const held = holdingOf(holding.result, holding.initialCash)
    expect(held?.value).toBeCloseTo(47_893.82, 2)
    expect(held?.cash).toBe(2500)
    // The cash the buy took, its fee included (price × quantity alone is 47,452.50).
    expect(held?.cost).toBeCloseTo(47_500, 6)
    expect(paperFigures(snapshotOf('paper/fed.buy'))).toBeUndefined()
    expect(holdingOf(snapshotOf('paper/fed.buy').result, 50_000)).toBeUndefined()
  })

  it('counts every buy of the open position in its cost, and only those since it opened', () => {
    const { result } = snapshotOf('paper/fed.holding')
    const curve = [
      point(1, 50_000, 0),
      // A first position, closed again: not part of the open one.
      point(2, 40_000, 10_000),
      point(3, 50_500, 0),
      point(4, 30_500, 20_000),
      // A second buy into the open position.
      point(5, 10_500, 41_000),
      point(6, 10_500, 40_000),
    ]
    expect(holdingOf({ ...result, equity: curve }, 50_000)?.cost).toBe(40_000)
    // Opened on the first point: what it spent is measured from the initial cash.
    expect(holdingOf({ ...result, equity: [point(1, 20_000, 30_000)] }, 50_000)?.cost).toBe(30_000)
    expect(holdingOf({ ...result, equity: [point(1, 20_000, 30_000)] }, undefined)?.cost).toBeUndefined()
    expect(
      holdingOf({ ...result, equity: [point(1, 50_000, 0), point(2, undefined, 30_000)] }, 50_000)?.cost,
    ).toBeUndefined()
  })
})

describe('paper trading · what is sent', () => {
  it('starts an account with shares as fractions [D-P7-01] [D-P7-12]', () => {
    expect(paperStartBody(newPaperDraft())).toEqual({
      symbol: 'BTC-USDT',
      strategyType: 'MANUAL',
      interval: '1m',
      initialCash: 10000,
      feeRate: 0.001,
      slippageBps: 5,
      positionSize: 0.95,
    })
    expect(newPaperDraft(snapshotOf('paper/from-backtest'))).toMatchObject({
      symbol: 'BTC-USDT',
      strategy: 'MACD',
      interval: '1m',
      initialCash: '10000',
    })
    expect(paperProblems(newPaperDraft())).toEqual({})
    expect(
      paperProblems({ ...newPaperDraft(), initialCash: '', feePct: '12', slippageBps: '2.5', positionPct: '0' }),
    ).toEqual({
      initialCash: '初始资金须大于 0',
      feePct: '手续费率须在 0–10% 之间',
      slippageBps: '滑点须为不小于 0 的整数',
      positionPct: '仓位比例须大于 0%、不超过 100%',
    })
  })

  it('marks a bar written by hand as manual, with its signal [D-P7-13]', () => {
    expect(debugBarBody({ open: 100, close: 101, signal: 'BUY' }, '1m', 1_792_750_846_452)).toEqual({
      timestamp: 1_792_750_846_452,
      open: 100,
      close: 101,
      signal: 'BUY',
      signalLabel: 'MANUAL BUY',
      feedMode: 'MANUAL_DEBUG',
      interval: '1m',
      signalSource: 'MANUAL',
      dataSource: 'MANUAL',
      dataFreshnessMs: 0,
    })
  })

  it('names a feed’s usage event after the account, pair, interval, bar time, source and signal [D-P7-14] [D-P7-18]', () => {
    const fed = paperSignalEvent(
      snapshotOf('paper/fed.realtime'),
      {
        signal: undefined,
        signalSource: 'SYSTEM',
        dataSource: undefined,
        feedMode: 'REALTIME',
        interval: '1m',
        at: undefined,
      },
      120,
    )
    expect(fed.symbol).toBe('BTC-USDT')
    expect(fed.latencyMs).toBe(120)
    expect(fed.extra).toEqual({
      source: 'paper-trading',
      accountId: 'e404eb26a93440fda2b49766920efd92',
      feedMode: 'REALTIME',
      signal: 'HOLD',
      signalSource: 'SYSTEM',
      dataSource: 'REALTIME_KLINE',
      dataFreshnessMs: 106_170,
      interval: '1m',
      advisoryOnly: true,
      lastBarTimestamp: 1_792_750_740_000,
      decisionTraceId: 'paper:e404eb26a93440fda2b49766920efd92:BTC-USDT:1m:1792750740000:SYSTEM:HOLD',
      decisionTriggerTimestamp: 1_792_750_740_000,
      strategyType: 'MANUAL',
      resultTotalReturnPct: 0,
      resultMaxDrawdownPct: 0,
      resultWinRatePct: 0,
      resultTotalTrades: 0,
      resultFinalCapital: 50000,
    })
    const manual = paperSignalEvent(
      snapshotOf('paper/fed.buy'),
      { signal: 'BUY', signalSource: 'MANUAL', dataSource: 'MANUAL', feedMode: 'MANUAL_DEBUG', interval: '1m', at: 5 },
      40,
    )
    expect(String(manual.extra['decisionTraceId'])).toMatch(
      /^paper:e404eb26a93440fda2b49766920efd92:BTC-USDT:1m:\d+:MANUAL:BUY$/,
    )
    // What the answer leaves out comes from the request; odd characters and gaps are written safely.
    const odd = paperSignalEvent(
      { ...snapshotOf('paper/started'), accountId: 'a b', symbol: undefined, interval: undefined },
      {
        signal: undefined,
        signalSource: 'SYSTEM',
        dataSource: undefined,
        feedMode: 'REALTIME',
        interval: undefined,
        at: undefined,
      },
      1,
    )
    expect(odd.extra).toMatchObject({
      decisionTraceId: 'paper:a_b:UNSPECIFIED:UNSPECIFIED:UNSPECIFIED:SYSTEM:UNSPECIFIED',
      signal: null,
      dataSource: null,
      lastBarTimestamp: null,
      resultTotalReturnPct: 400,
    })
  })

  it('keeps an account id from the address only when it can be one', () => {
    expect(paperAccountOf('e404eb26a93440fda2b49766920efd92')).toBe('e404eb26a93440fda2b49766920efd92')
    expect(paperAccountOf('paper-source-123')).toBe('paper-source-123')
    for (const text of [undefined, '', '../x', 'a'.repeat(65)]) expect(paperAccountOf(text)).toBeUndefined()
  })
})
