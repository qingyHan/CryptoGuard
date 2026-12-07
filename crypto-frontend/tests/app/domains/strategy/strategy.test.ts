import { describe, expect, it } from 'vitest'

import {
  draftOf,
  draftProblems,
  matchesFilter,
  newDraft,
  parameterSummary,
  statisticsOf,
  strategyFilterOf,
  strategySearchOf,
  typeOf,
  withType,
  type Strategy,
} from '@/domains/strategy'
import { strategyBody } from '@/domains/strategy/model/draft'
import { parameterProblem } from '@/domains/strategy/model/registry'
import { problemsOf, savedStrategyOf, strategiesFrom, symbolsOf } from '@/domains/strategy/model/strategy'
import { sample } from '@test/fixtures/samples'
import parameterCases from '../../../../../tests/fixtures/strategy-parameter-cases.json' with { type: 'json' }

function dataOf(name: 'strategies/list.ok' | 'strategies/validate.ok' | 'strategies/validate.refused'): unknown {
  const { body } = sample(name)
  if (typeof body !== 'object' || body === null || !('data' in body)) throw new TypeError('No data.')
  return body.data
}

const listData = (): unknown => dataOf('strategies/list.ok')

/** A strategy read from a row with `fields` over a plain one. */
function strategy(fields: Readonly<Record<string, unknown>> = {}): Strategy {
  const [read] = strategiesFrom([
    { id: 9, strategyName: 'BTC 暴涨', strategyType: 'PRICE_SPIKE', symbols: 'BTC-USDT', enabled: true, ...fields },
  ])
  if (read === undefined) throw new TypeError('Not read.')
  return read
}

describe('strategies · reading', () => {
  it('reads the list as the backend writes it, and a page of it', () => {
    const list = strategiesFrom(listData())
    expect(list.map((each) => each.id)).toEqual([3, 1, 2, 4])
    expect(list[0]).toEqual({
      id: 3,
      name: 'BNB 交易量异常检测',
      type: 'VOLUME_ANOMALY',
      symbols: ['BNB-USDT'],
      parameters: { baseWindow: 24, multiplier: 3 },
      enabled: true,
      triggerCount: 2,
      lastTriggerAt: Date.parse('2026-10-20T07:31:36Z'),
      description: '当BNB交易量超过24小时均值3倍时触发',
    })
    expect(list[1]?.lastTriggerAt).toBeUndefined()
    expect(strategiesFrom({ records: [{ id: 1 }] }).map((each) => each.id)).toEqual([1])
    expect(() => strategiesFrom({ data: [] })).toThrow(TypeError)
    expect(strategiesFrom([{ strategyName: 'no id' }, 'row', { id: 1.5 }])).toEqual([])
  })

  it('reads the problems the backend finds in the stored parameters, and none as none [R-06→M106]', () => {
    const { body } = sample('strategies/list.non-compliant')
    const rows = typeof body === 'object' && body !== null && 'data' in body ? body.data : undefined
    const list = strategiesFrom(rows)
    expect(list.find((each) => each.id === 2)?.parameterProblems).toEqual([
      { field: 'parameters.threshold', code: 'OUT_OF_RANGE', message: 'threshold 须在 0.1 到 50 之间，收到：80' },
    ])
    expect(list.find((each) => each.id === 1)?.parameterProblems).toEqual([])
    // An older backend says nothing: unknown, not "no problems"
    expect(strategy().parameterProblems).toBeUndefined()
    expect(() => strategy({ parameterProblems: [{ field: 'x' }] })).toThrow(TypeError)
  })

  it('reads an optional runtime observation without confusing it with trigger statistics or save results', () => {
    const now = Date.now()
    const evaluation = {
      status: 'PARTIALLY_EVALUATED',
      observedAt: new Date(now - 1000).toISOString(),
      validUntil: new Date(now + 29_000).toISOString(),
      targetCount: 2,
      evaluatedTargetCount: 1,
      reasons: { QUOTE_STORE_UNAVAILABLE: 1 },
    }
    expect(strategy({ evaluation, triggerCount: 0 })).toMatchObject({ triggerCount: 0 })
    expect(strategy({ evaluation }).evaluation).toEqual({
      status: 'PARTIALLY_EVALUATED',
      observedAt: now - 1000,
      validUntil: now + 29_000,
      targetCount: 2,
      evaluatedTargetCount: 1,
      reasons: new Map([['QUOTE_STORE_UNAVAILABLE', 1]]),
    })
    expect(strategy({ evaluation, enabled: false }).evaluation).toBeUndefined()
    expect(savedStrategyOf({ id: 9, enabled: true, evaluation }).evaluation).toBeUndefined()
    expect(strategy().evaluation).toBeUndefined()
    for (const unusable of [
      null,
      { ...evaluation, observedAt: undefined },
      { ...evaluation, observedAt: 'yesterday' },
      { ...evaluation, observedAt: new Date(now + 10_000).toISOString() },
      { ...evaluation, validUntil: new Date(now).toISOString() },
      { ...evaluation, status: 'EVALUATED' },
      { ...evaluation, evaluatedTargetCount: 3 },
      { ...evaluation, reasons: { QUOTE_STORE_UNAVAILABLE: -1 } },
    ]) {
      expect(strategy({ evaluation: unusable })).toMatchObject({ id: 9, evaluation: undefined })
    }
  })

  it('refuses parameters that are not an object or JSON text of one [D-S7-08]', () => {
    expect(() => strategy({ parameters: '{bad' })).toThrow('策略参数响应格式无效')
    expect(() => strategy({ parameters: '[1]' })).toThrow('策略参数响应格式无效')
    expect(() => strategy({ parameters: 5 })).toThrow('策略参数响应格式无效')
    expect(strategy({ parameters: '{"threshold":5}' }).parameters).toEqual({ threshold: 5 })
  })

  it('reads missing parameters as none [D-S7-09]', () => {
    expect(strategy({ parameters: null }).parameters).toEqual({})
    expect(strategy().parameters).toEqual({})
  })

  it('reads only true, 1 and "1" as on [D-S7-10]', () => {
    for (const enabled of [true, 1, '1']) expect(strategy({ enabled }).enabled).toBe(true)
    for (const enabled of [false, 0, '0', 'true', null, undefined]) expect(strategy({ enabled }).enabled).toBe(false)
  })

  it('reads * as every pair, and a list of pairs normalized and once each', () => {
    expect(symbolsOf('*')).toBe('all')
    expect(symbolsOf(' btc_usdt, ETH-USDT ,btc-usdt')).toEqual(['BTC-USDT', 'ETH-USDT'])
    expect(symbolsOf(undefined)).toBe('all')
    expect(() => savedStrategyOf({ strategyName: 'x' })).toThrow(TypeError)
    expect(savedStrategyOf({ id: 6, strategyName: 'x' }).name).toBe('x')
    expect(strategy({ strategyName: undefined, strategyType: undefined })).toMatchObject({
      name: '策略 9',
      type: '未知类型',
    })
  })

  it('counts the list: all, on, and by type', () => {
    const counts = statisticsOf([strategy(), strategy({ enabled: false }), strategy({ strategyType: 'WHALE_TRADE' })])
    expect(counts.total).toBe(3)
    expect(counts.enabled).toBe(2)
    expect([...counts.byType]).toEqual([
      ['PRICE_SPIKE', 2],
      ['WHALE_TRADE', 1],
    ])
  })
})

describe('strategies · types and parameters', () => {
  it('says each parameter with its unit, and a missing one as missing rather than 0', () => {
    expect(parameterSummary('PRICE_SPIKE', { threshold: 5, timeWindow: 60 })).toEqual([
      '上涨阈值 5%',
      '时间窗口 60 分钟',
    ])
    expect(parameterSummary('VOLUME_ANOMALY', { multiplier: 2.5 })).toEqual(['倍数 2.5 倍', '基准窗口 未提供'])
    expect(parameterSummary('WHALE_TRADE', { minAmount: 100000 })).toEqual(['最小金额 100,000 USDT'])
    // A number written as text is read as the engine reads it; other text is not a number.
    expect(parameterSummary('PRICE_DROP', { threshold: '3', timeWindow: 0 })).toEqual([
      '下跌阈值 3%',
      '时间窗口 0 分钟',
    ])
    expect(parameterSummary('PRICE_DROP', { threshold: 'abc', timeWindow: true })).toEqual([
      '下跌阈值 未提供',
      '时间窗口 未提供',
    ])
    expect(parameterSummary('WHALE_ALERT', { minAmount: 200000 })).toEqual(['最小金额 200,000 USDT'])
    expect(parameterSummary('VOLATILITY_ALERT', { window: 30, mode: 'atr' })).toEqual(['window 30', 'mode "atr"'])
  })

  // Whether the engine runs a type is no longer kept here: the backend refuses to save or switch on one it does not run.
  it('offers the four current types; edits two older ones as their twins and keeps the other two as stored [FR-39→M91]', () => {
    expect(typeOf('PRICE_SPIKE')).toMatchObject({ label: '价格暴涨', creatable: true, editable: true })
    // The engine runs a volume alert as a volume anomaly, a whale alert as a whale trade.
    expect(typeOf('VOLUME_ALERT')).toMatchObject({ creatable: false, editable: true })
    expect(typeOf('VOLUME_ALERT').parameters).toBe(typeOf('VOLUME_ANOMALY').parameters)
    expect(typeOf('WHALE_ALERT')).toMatchObject({ label: '巨鲸预警（旧类型）', creatable: false, editable: true })
    expect(typeOf('WHALE_ALERT').parameters).toBe(typeOf('WHALE_TRADE').parameters)
    for (const name of ['PRICE_ALERT', 'VOLATILITY_ALERT', 'SOMETHING']) {
      expect(typeOf(name)).toMatchObject({ creatable: false, editable: false, parameters: [] })
    }
    expect(typeOf('SOMETHING').label).toBe('SOMETHING')
  })

  it('checks the shared ranges and integer windows without restricting decimal parameters', () => {
    const [threshold, timeWindow] = typeOf('PRICE_SPIKE').parameters
    if (threshold === undefined || timeWindow === undefined) throw new TypeError('parameters')
    expect(parameterProblem(threshold, '5')).toBeUndefined()
    expect(parameterProblem(threshold, '0.1')).toBeUndefined()
    expect(parameterProblem(threshold, '')).toBe('请填写上涨阈值（0.1%–50%）')
    expect(parameterProblem(threshold, '50.5')).toBe('上涨阈值须在 0.1%–50%之间')
    expect(parameterProblem(threshold, 'abc')).toBe('上涨阈值须在 0.1%–50%之间')
    expect(parameterProblem(threshold, '1.25')).toBeUndefined()
    expect(parameterProblem(timeWindow, '1.5')).toBe('时间窗口须为整数')
    expect(parameterProblem(timeWindow, '1.0000000001')).toBe('时间窗口须为整数')
  })

  it.each(parameterCases.cases)('uses the same parameter behavior as Java: $id', (each) => {
    const draft = {
      ...newDraft(each.type),
      name: '共享参数行为样本',
      allSymbols: true,
      parameters: Object.fromEntries(Object.entries(each.parameters).map(([key, value]) => [key, String(value)])),
    }
    const problems = draftProblems(draft)
    expect(Object.keys(problems).toSorted()).toEqual(
      each.errors.map((problem) => problem.field.replace('parameters.', 'parameter:')).toSorted(),
    )
  })

  it.each(parameterCases.cases.filter((each) => each.errors.length === 0))(
    'preserves valid stored parameters when only the name changes: $id',
    (each) => {
      const existing = strategy({ strategyType: each.type, parameters: each.parameters })
      const editing = { ...draftOf(existing), name: '只改名称' }
      expect(draftProblems(editing)).toEqual({})
      expect(strategyBody(editing)['parameters']).toEqual(
        Object.fromEntries(Object.entries(each.parameters).map(([key, value]) => [key, Number(value)])),
      )
    },
  )
})

describe('strategies · the draft', () => {
  it('starts a new strategy on, with the type’s defaults, and checks what the backend checks', () => {
    const draft = newDraft('PRICE_SPIKE')
    expect(draft).toMatchObject({ enabled: true, parameters: { threshold: '5', timeWindow: '60' } })
    expect(draftProblems(draft)).toEqual({ name: '请填写策略名称', symbols: '请选择交易对，或选「全部交易对」' })
    expect(draftProblems({ ...draft, name: 'x'.repeat(101), allSymbols: true, description: 'y'.repeat(501) })).toEqual({
      name: '名称最多 100 个字符',
      description: '描述最多 500 个字符',
    })
    expect(draftProblems({ ...draft, name: 'ok', symbols: ['BTC-USDT'], parameters: { threshold: '99' } })).toEqual({
      'parameter:threshold': '上涨阈值须在 0.1%–50%之间',
      'parameter:timeWindow': '请填写时间窗口（1–1440 分钟）',
    })
    expect(draftProblems({ ...draft, type: '' })).toMatchObject({ type: '请选择策略类型' })
  })

  it('restores what was typed for a type when switching back to it', () => {
    const typed = { ...newDraft('PRICE_SPIKE'), parameters: { threshold: '7', timeWindow: '15' } }
    const whale = withType(typed, 'WHALE_TRADE')
    expect(whale.parameters).toEqual({ minAmount: '100000' })
    expect(withType(whale, 'PRICE_SPIKE').parameters).toEqual({ threshold: '7', timeWindow: '15' })
  })

  it('sends pairs comma-separated or *, numbers for parameters, and the strategy’s on/off state', () => {
    const draft = {
      ...draftOf(strategy({ parameters: { threshold: 5 }, enabled: false })),
      symbols: ['BTC-USDT', 'ETH-USDT'],
    }
    expect(draft.parameters).toEqual({ threshold: '5', timeWindow: '60' })
    expect(strategyBody(draft)).toEqual({
      strategyName: 'BTC 暴涨',
      strategyType: 'PRICE_SPIKE',
      symbols: 'BTC-USDT,ETH-USDT',
      parameters: { threshold: 5, timeWindow: 60 },
      description: '',
      enabled: false,
    })
    expect(strategyBody({ ...draft, allSymbols: true })).toMatchObject({ symbols: '*' })
  })

  it('keeps the stored parameters of a type that is not edited here', () => {
    const legacy = strategy({ strategyType: 'VOLATILITY_ALERT', parameters: { window: 30, mode: 'atr' }, symbols: '*' })
    const draft = draftOf(legacy)
    expect(draft).toMatchObject({ allSymbols: true, symbols: [], parameters: { window: '30', mode: 'atr' } })
    expect(draftProblems({ ...draft, name: 'ok' })).toEqual({})
    expect(strategyBody(draft, legacy.parameters)).toMatchObject({ parameters: { window: 30, mode: 'atr' } })
    expect(
      draftOf(strategy({ strategyType: 'VOLATILITY_ALERT', parameters: { nested: { a: 1 } } })).parameters,
    ).toEqual({
      nested: '{"a":1}',
    })
  })
})

describe('strategies · the backend’s check [FR-09→M91]', () => {
  it('reads each problem with its field, code and words; none when valid', () => {
    expect(problemsOf(dataOf('strategies/validate.ok'))).toEqual([])
    expect(problemsOf(dataOf('strategies/validate.refused'))).toEqual([
      { field: 'parameters.threshold', code: 'OUT_OF_RANGE', message: 'threshold 须在 0.1 到 50 之间，收到：60' },
      { field: 'symbols', code: 'NOT_COLLECTABLE', message: '交易对不在可采集范围内：DOGE-USDT' },
    ])
  })

  it('does not read an answer without problems, with a problem lacking its words, or one that contradicts itself', () => {
    expect(() => problemsOf({ valid: true })).toThrow(TypeError)
    expect(() => problemsOf({ valid: false, errors: [{ field: 'symbols', code: 'NOT_COLLECTABLE' }] })).toThrow(
      TypeError,
    )
    expect(() => problemsOf({ valid: false, errors: [] })).toThrow(TypeError)
    expect(() =>
      problemsOf({ valid: true, errors: [{ field: 'symbols', code: 'REQUIRED', message: '交易对必填' }] }),
    ).toThrow(TypeError)
  })
})

describe('strategies · conditions', () => {
  it('reads conditions from the address and writes back only those set', () => {
    expect(strategyFilterOf({})).toEqual({ search: '', type: undefined, state: undefined })
    const filter = strategyFilterOf({ q: '  BTC ', type: 'price_spike', state: 'disabled' })
    expect(filter).toEqual({ search: 'BTC', type: 'PRICE_SPIKE', state: 'disabled' })
    expect(strategySearchOf(filter)).toEqual({ q: 'BTC', type: 'PRICE_SPIKE', state: 'disabled' })
    expect(strategySearchOf(strategyFilterOf({}))).toEqual({ q: undefined, type: undefined, state: undefined })
    expect(strategyFilterOf({ type: 'x y', state: 'on' })).toEqual({ search: '', type: undefined, state: undefined })
  })

  it('matches the name, the description and the type’s name, ignoring case', () => {
    const item = strategy({ description: 'Watches the BTC pump' })
    const none = { search: '', type: undefined, state: undefined }
    expect(matchesFilter(item, { ...none, search: 'pump' })).toBe(true)
    expect(matchesFilter(item, { ...none, search: '暴涨' })).toBe(true)
    expect(matchesFilter(item, { ...none, search: 'whale' })).toBe(false)
    expect(matchesFilter(item, { ...none, type: 'PRICE_DROP' })).toBe(false)
    expect(matchesFilter(item, { ...none, state: 'disabled' })).toBe(false)
    expect(matchesFilter(item, { ...none, state: 'enabled' })).toBe(true)
  })
})
