import { describe, expect, it } from 'vitest'

import {
  backtestAddressOf,
  backtestProblems,
  diffText,
  drawdownOf,
  equityReturnText,
  fillCounts,
  newBacktestDraft,
  returnOf,
  type BacktestDraft,
} from '@/domains/execution'
import { backtestBody, backtestJobOf, catalogueFrom, recentRunsFrom } from '@/domains/execution/model/backtest'
import { resultFrom } from '@/domains/execution/model/result'
import { sample, type SampleName } from '@test/fixtures/samples'

function dataOf(name: SampleName): unknown {
  const { body } = sample(name)
  if (typeof body !== 'object' || body === null || !('data' in body)) throw new TypeError(`${name} has no data.`)
  return body.data
}

const NOW = Date.parse('2026-10-22T00:00:00Z')

describe('backtests · the catalogue', () => {
  it('reads names or objects named by id, code or name', () => {
    expect(catalogueFrom(dataOf('backtests/strategies.ok')).map((entry) => entry.id)).toEqual([
      'MACD',
      'RSI',
      'BOLLINGER',
      'KDJ',
    ])
    expect(catalogueFrom(['macd', { code: 'rsi' }, { name: 'kdj', description: 'x' }])).toEqual([
      { id: 'MACD', name: 'macd', description: undefined },
      { id: 'RSI', name: 'rsi', description: undefined },
      { id: 'KDJ', name: 'kdj', description: 'x' },
    ])
    expect(catalogueFrom([])).toEqual([])
  })

  it('refuses a catalogue that is not a list of named strategies [D-B7-09]', () => {
    for (const data of [null, {}, false, [null], [''], [{ description: '开发中' }]]) {
      expect(() => catalogueFrom(data)).toThrow('策略目录响应格式无效')
    }
  })
})

describe('backtests · the draft', () => {
  it.each(['-1', '10000', '20000', '2147483647'])('rejects slippage %s before run submission', (slippageBps) => {
    expect(backtestProblems({ ...newBacktestDraft(NOW), slippageBps })).toHaveProperty('slippageBps')
  })

  it.each(['0', '9999'])('accepts positive execution price boundaries at %s bps', (slippageBps) => {
    expect(backtestProblems({ ...newBacktestDraft(NOW), slippageBps })).toEqual({})
  })

  it('starts on MACD over the last day of 1-minute bars with the baseline money settings', () => {
    const draft = newBacktestDraft(NOW)
    expect(draft).toMatchObject({
      strategy: 'MACD',
      symbol: 'BTC-USDT',
      start: NOW - 86_400_000,
      end: NOW,
      mode: 'kline',
      interval: '1m',
    })
    expect(backtestProblems(draft)).toEqual({})
  })

  it('checks the window, the money settings and every parameter against the engine’s ranges', () => {
    const draft = newBacktestDraft(NOW)
    expect(backtestProblems({ ...draft, start: NOW, end: NOW })).toEqual({ window: '开始时间必须早于结束时间' })
    expect(backtestProblems({ ...draft, start: NOW - 32 * 86_400_000 })).toEqual({ window: '回测区间最长 31 天' })
    expect(backtestProblems({ ...draft, start: NOW - 31 * 86_400_000 })).toEqual({})
    expect(
      backtestProblems({ ...draft, initialCash: '0', feePct: '11', slippageBps: '1.5', positionPct: '120' }),
    ).toEqual({
      initialCash: '初始资金须大于 0',
      feePct: '手续费率（%）须在 0–10 之间',
      slippageBps: '滑点（bps）须为整数',
      positionPct: '仓位比例须大于 0%、不超过 100%',
    })
    const macd = (fastPeriod: string, slowPeriod: string): BacktestDraft => ({
      ...draft,
      parameters: { ...draft.parameters, MACD: { fastPeriod, slowPeriod, signalPeriod: '9' } },
    })
    expect(backtestProblems(macd('1', '26'))).toEqual({ 'parameter:fastPeriod': '快线周期须在 2–100 之间' })
    expect(backtestProblems(macd('30', '20'))).toEqual({ 'parameter:slowPeriod': '慢线周期须大于快线周期' })
    const rsi: BacktestDraft = {
      ...draft,
      strategy: 'RSI',
      parameters: { ...draft.parameters, RSI: { rsiPeriod: '14', oversoldThreshold: '70', overboughtThreshold: '30' } },
    }
    expect(backtestProblems(rsi)).toEqual({ 'parameter:overboughtThreshold': '超买线须高于超卖线' })
    const bollinger: BacktestDraft = {
      ...draft,
      strategy: 'BOLLINGER',
      parameters: { ...draft.parameters, BOLLINGER: { bollingerPeriod: '20', stdDevMultiplier: '2.555' } },
    }
    expect(backtestProblems(bollinger)).toEqual({ 'parameter:stdDevMultiplier': '标准差倍数最多 2 位小数' })
  })

  it('sends times in ms, shares as fractions and the strategy’s parameters nested, without touching the draft [D-B7-48] [D-B7-04]', () => {
    const draft = Object.freeze({
      ...newBacktestDraft(NOW),
      mode: 'trade-ticks' as const,
      feePct: '0.1',
      positionPct: '95',
    })
    expect(backtestBody(draft)).toEqual({
      strategyType: 'MACD',
      symbol: 'BTC-USDT',
      startTime: NOW - 86_400_000,
      endTime: NOW,
      interval: '1m',
      dataSource: 'TRADE',
      engineMode: 'TICK',
      initialCash: 10000,
      feeRate: 0.001,
      slippageBps: 5,
      positionSize: 0.95,
      strategyParams: { fastPeriod: 12, slowPeriod: 26, signalPeriod: 9 },
    })
    expect(backtestBody({ ...draft, mode: 'trade-bars' })).toMatchObject({ dataSource: 'TRADE', engineMode: 'BAR' })
    expect(backtestBody({ ...draft, mode: 'kline' })).toMatchObject({ dataSource: 'KLINE', engineMode: 'BAR' })
  })
})

describe('backtests · answers', () => {
  it('reads a job: where it has got to, the run it made and how its data was read; refuses one without an id [D-B7-26→M87]', () => {
    const queued = backtestJobOf(dataOf('backtests/job.queued'))
    expect(queued).toMatchObject({ status: 'queued', phase: 'queued', cancelRequested: false, runId: undefined })
    expect(queued.submittedAt).toBeGreaterThan(0)
    expect(queued.startedAt).toBeUndefined()
    const done = backtestJobOf(dataOf('backtests/job.succeeded'))
    expect(done).toMatchObject({
      status: 'succeeded',
      phase: 'done',
      dataSource: 'KLINE',
      engineMode: 'BAR',
      dataVersion: '13b0fd8ddcd47975',
      errorCode: undefined,
    })
    expect(done.runId).toMatch(/^[a-f0-9]{32}$/)
    expect(backtestJobOf(dataOf('backtests/job.failed.few-bars'))).toMatchObject({
      status: 'failed',
      errorCode: 40_001,
      runId: undefined,
    })
    expect(backtestJobOf(dataOf('backtests/job.cancel'))).toMatchObject({
      status: 'running',
      phase: 'running-strategy',
      cancelRequested: true,
    })
    for (const data of [
      {},
      { jobId: 'job-1', status: 'QUEUED' },
      { jobId: '0a1b2c3d4e5f60718293a4b5c6d7e8f9', status: 'PAUSED' },
      // A job that says it succeeded must name its run.
      { jobId: '0a1b2c3d4e5f60718293a4b5c6d7e8f9', status: 'SUCCEEDED' },
      null,
    ]) {
      expect(() => backtestJobOf(data)).toThrow('回测任务响应格式无效')
    }
  })

  it('reads a result with every fill and the equity curve, and counts fills and closed rounds apart', () => {
    const result = resultFrom(dataOf('backtests/result.ok'))
    expect(result).toMatchObject({
      strategyName: 'MACD Cross Strategy',
      totalReturnPct: -4.54786,
      maxDrawdownPct: 6.263177,
      closedRounds: 21,
      noLosingRound: false,
    })
    expect(result.fills[0]).toMatchObject({ side: 'BUY', profit: undefined })
    expect(result.fills[1]?.profit).toBeCloseTo(-34.86, 2)
    expect(fillCounts(result)).toEqual({ fills: 8, rounds: 4 })
    expect(result.equity[0]).toEqual({ at: 1_792_481_220_000, equity: 10000, cash: 10000, position: 0 })
    expect(resultFrom({ profitFactor: null })).toMatchObject({ profitFactor: undefined, noLosingRound: true })
    expect(resultFrom({})).toMatchObject({ profitFactor: undefined, noLosingRound: false })
    // The backend leaves nulls out: winning rounds and no losing one say the same.
    expect(resultFrom({ winningTrades: 1, losingTrades: 0 })).toMatchObject({ noLosingRound: true })
    expect(resultFrom({ winningTrades: 0, losingTrades: 0 })).toMatchObject({ noLosingRound: false })
    expect(
      resultFrom({
        trades: [{ type: 'HOLD' }, { type: 'sell', profit: 5 }],
        equityCurve: [{ timestamp: 2 }, { timestamp: 3000, equity: 1 }],
      }),
    ).toMatchObject({
      fills: [{ side: 'SELL', profit: 5 }],
      equity: [{ at: 3_000_000, equity: 1 }],
    })
    expect(() => resultFrom('result')).toThrow(TypeError)
  })

  it('measures the drawdown from the initial capital up, and a return only against capital', () => {
    const points = [
      { at: 1, equity: 9_000, cash: undefined, position: undefined },
      { at: 2, equity: 12_000, cash: undefined, position: undefined },
      { at: 3, equity: 10_800, cash: undefined, position: undefined },
    ]
    expect(drawdownOf(points, 10_000).map((point) => Number(point.value.toFixed(2)))).toEqual([-10, 0, -10])
    expect(returnOf(11_000, 10_000)).toBeCloseTo(10)
    expect(returnOf(11_000, 0)).toBeUndefined()
  })

  it('says a return against no capital cannot be computed, and never NaN or Infinity [D-B7-28]', () => {
    expect(equityReturnText(11_000, 10_000)).toBe('+10.00%')
    expect(equityReturnText(11_000, 0)).toBe('不可计算')
    expect(equityReturnText(9_000, 10_000)).toBe('−10.00%')
  })

  it('reads the recent runs, both finished states as finished, and refuses a list that is not one [D-B7-38]', () => {
    const runs = recentRunsFrom(dataOf('backtests/recent.ok'))
    expect(runs[0]).toMatchObject({
      runId: 'ec38359978774842b42aed75f317fb72',
      strategy: 'MACD',
      symbol: 'BTC-USDT',
      interval: '1m',
      startAt: Date.parse('2026-10-20T00:00:00Z'),
      endAt: Date.parse('2026-10-22T00:00:00Z'),
      completed: true,
      status: 'SUCCESS',
    })
    expect(
      recentRunsFrom([{ runId: 'a', status: 'COMPLETED' }, { runId: 'b', status: 'FAILED' }, { status: 'x' }]).map(
        (run) => run.completed,
      ),
    ).toEqual([true, false])
    for (const data of [{ records: [] }, null, [1], ['run']])
      expect(() => recentRunsFrom(data)).toThrow('回测历史响应格式无效')
  })

  it('never shows an unknown figure as 0 or as a favourable difference [D-B7-41]', () => {
    expect(diffText(3, 1)).toBe('+2.00')
    expect(diffText(1, 3)).toBe('−2.00')
    expect(diffText(1, 1)).toBe('0.00')
    expect(diffText(undefined, 1)).toBe('—')
    expect(diffText(1, undefined)).toBe('—')
  })

  it('keeps a well-formed run id and two to four compared runs from the address', () => {
    const id = 'ec38359978774842b42aed75f317fb72'
    const other = 'be968100b8ca4b9d9a0a3a3a3a3a3a3a'
    expect(backtestAddressOf({ run: id, compare: `${id},bad,${other},${id}` })).toEqual({
      run: id,
      compare: [id, other],
    })
    expect(backtestAddressOf({ run: 'run-1' })).toEqual({ run: undefined, compare: [] })
    const many = ['1', '2', '3', '4', '5'].map((digit) => digit.repeat(32))
    expect(backtestAddressOf({ compare: many.join(',') }).compare).toHaveLength(4)
  })
})
