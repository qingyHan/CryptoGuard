import { describe, expect, it } from 'vitest'

import {
  flowWidthOf,
  klinesOf,
  onchainOf,
  orderbookOf,
  replayFrom,
  shortAddress,
  tradesOf,
  VIEW_NAME,
  viewKindOf,
} from '@/domains/cognition'

const T0 = Date.parse('2026-10-21T03:00:00Z')
const MINUTE = 60_000

/** A good candle row as the sidecar writes it (snake_case, zone-less UTC text). */
const row = (minute: number, overrides: Record<string, unknown> = {}) => ({
  open_time: new Date(T0 + minute * MINUTE).toISOString().slice(0, 19),
  open: 100,
  high: 110,
  low: 90,
  close: 105,
  volume: 3,
  ...overrides,
})

describe('the answer’s views', () => {
  it('names each view the same whatever the case of its type, and shows an unknown one as data [C-C7-50]', () => {
    expect(viewKindOf('KLINE_TREND')).toBe('kline')
    expect(viewKindOf('kline_trend')).toBe('kline')
    expect(viewKindOf(' Orderbook_Area ')).toBe('orderbook')
    expect(viewKindOf('ORDERBOOK_SNAPSHOT')).toBe('orderbook')
    expect(viewKindOf('trade_burst')).toBe('trades')
    expect(viewKindOf('ONCHAIN_FLOW')).toBe('onchain')
    expect(viewKindOf('sandbox_replay')).toBe('counterfactual')
    expect(viewKindOf('COUNTERFACTUAL_DOUBLE_TRACK')).toBe('counterfactual')
    expect(viewKindOf('GENERIC')).toBe('data')
    expect(VIEW_NAME[viewKindOf('GENERIC')]).toBe('附带数据')
  })

  it('refuses a whole K-line window for any one bad row or a repeated time [C-C7-51]', () => {
    const bad = [
      { open_time: 'not a time' },
      { open_time: 0 },
      { open: 0 },
      { high: -1 },
      { close: '' },
      { open: true },
      { high: Number.POSITIVE_INFINITY },
      { low: 104 },
      { high: 104 },
      { volume: -1 },
    ]
    for (const overrides of bad) {
      expect(klinesOf({ klines: [row(0), row(1, overrides)] })).toEqual({ status: 'invalid' })
    }
    expect(klinesOf([row(0), row(0)])).toEqual({ status: 'invalid' })
    expect(klinesOf('rows')).toEqual({ status: 'invalid' })
  })

  it('sorts a newest-first window without touching it, reads tuples, and tells empty from invalid [C-C7-52]', () => {
    const given = [row(2), row(1), row(0)]
    const copy = structuredClone(given)
    const reading = klinesOf({ klines: given, interval: '15m' })
    expect(given).toEqual(copy)
    expect(reading).toMatchObject({ status: 'ok', interval: '15m', volumeUnknown: 0 })
    expect(reading.status === 'ok' ? reading.candles.map((candle) => candle.at) : []).toEqual([
      T0,
      T0 + MINUTE,
      T0 + 2 * MINUTE,
    ])

    expect(klinesOf([[T0, 100, 110, 90, 105]])).toMatchObject({
      status: 'ok',
      interval: '1m',
      volumeUnknown: 1,
      candles: [{ at: T0, open: 100, high: 110, low: 90, close: 105, volume: undefined }],
    })
    expect(klinesOf({ klines: [] })).toEqual({ status: 'empty' })
  })

  it('accumulates depth from the best price, leaving a level without price or quantity out [C-C7-53]', () => {
    const book = orderbookOf({
      bids: [
        [100, 2],
        [99, 3],
        [98, null],
      ],
      asks: [
        [101, 1],
        [102, 4],
      ],
      provenance: 'observed',
    })
    expect(book).toMatchObject({
      bids: [
        { price: 100, quantity: 2, cumulative: 2 },
        { price: 99, quantity: 3, cumulative: 5 },
      ],
      asks: [
        { price: 101, quantity: 1, cumulative: 1 },
        { price: 102, quantity: 4, cumulative: 5 },
      ],
      mid: 100.5,
      bidTotal: 5,
      askTotal: 5,
      imbalance: 0,
      skipped: 1,
      source: 'observed',
    })
  })

  it('marks a synthetic or undeclared book as not observed [C-C7-50]', () => {
    expect(orderbookOf({ bids: [], asks: [], synthetic: true })?.source).toBe('synthetic')
    expect(orderbookOf({ bids: [], asks: [], provenance: 'whatever' })?.source).toBe('undeclared')
    expect(orderbookOf({ bids: [], asks: [] })).toMatchObject({
      source: 'undeclared',
      mid: undefined,
      imbalance: undefined,
    })
    expect(orderbookOf([])).toBeUndefined()
  })

  it('lists trades newest first without touching them, counting a maker buyer as a sale [C-C7-54]', () => {
    const given = [
      { price: 100, qty: 1, maker: false, eventTime: T0, tradeId: 1 },
      { price: 100, qty: 2, m: true, time: T0 + MINUTE, id: 2 },
      { price: 100, quantity: 1, isBuyerMaker: false, T: T0 + 2 * MINUTE },
      { price: 'x', qty: 1 },
    ]
    const copy = structuredClone(given)
    const reading = tradesOf({ trades: given })
    expect(given).toEqual(copy)
    expect(reading?.trades.map((trade) => trade.side)).toEqual(['buy', 'sell', 'buy'])
    expect(reading?.trades.map((trade) => trade.id)).toEqual([undefined, '2', '1'])
    expect(reading).toMatchObject({ buyAmount: 200, sellAmount: 200, buyShare: 0.5, skipped: 1 })
  })

  it('gives no buy share at all when there are no trades, rather than 50/50', () => {
    expect(tradesOf([])).toEqual({ trades: [], buyAmount: 0, sellAmount: 0, buyShare: undefined, skipped: 0 })
  })

  it('shortens long addresses and caps a flow’s width at 6 [C-C7-55]', () => {
    expect(shortAddress('0x1234567890abcdef1234')).toBe('0x1234…1234')
    expect(shortAddress('0xshort')).toBe('0xshort')
    expect(flowWidthOf(undefined)).toBe(1)
    expect(flowWidthOf(4_000_000)).toBe(3)
    expect(flowWidthOf(50_000_000)).toBe(6)
  })

  it('reads transfers largest first, keeping one without an amount', () => {
    const reading = onchainOf({
      transfers: [
        { fromAddress: '0xa', toAddress: '0xb', amount: 1, asset: 'BTC', valueUsd: 80_000, blockTime: T0 },
        { fromAddress: '0xc', toAddress: '0xd', asset: 'ETH', amountUsd: 2_000_000, txHash: '0xt' },
        { fromAddress: '', toAddress: '0xd' },
      ],
    })
    expect(reading).toMatchObject({
      skipped: 1,
      transfers: [
        { from: '0xc', amount: undefined, usd: 2_000_000, txHash: '0xt' },
        { from: '0xa', amount: 1, usd: 80_000, at: T0 },
      ],
    })
  })

  it('takes a replay only with every track whole and the causal claim stated', () => {
    const replay = {
      symbol: 'BTC-USDT',
      targetTime: '2026-10-21 03:00:00',
      timestamps: ['2026-10-21 03:00:00'],
      realPrices: [1],
      counterfactualPrices: [1],
      realRsi: [50],
      counterfactualRsi: [50],
      causalClaim: false,
    }
    expect(replayFrom(replay)).toMatchObject({ targetAt: T0, narrative: '', causalClaim: false })
    expect(() => replayFrom({ ...replay, causalClaim: 'no' })).toThrow(TypeError)
    expect(() => replayFrom({ ...replay, realPrices: [] })).toThrow(TypeError)
    expect(() => replayFrom({ ...replay, timestamps: ['later'] })).toThrow(TypeError)
  })

  it('reads times as epoch ms or digits, numbers given as text, and skips rows that are not records', () => {
    expect(
      klinesOf([
        [String(T0), '100', '110', '90', '105', '1'],
        [T0 + MINUTE, 100, 110, 90, 105, null],
      ]),
    ).toMatchObject({
      status: 'ok',
      volumeUnknown: 1,
      candles: [{ at: T0, open: 100, volume: 1 }, { at: T0 + MINUTE }],
    })
    expect(klinesOf(['row'])).toEqual({ status: 'invalid' })
    expect(klinesOf([[T0, '1e999', 110, 90, 105]])).toEqual({ status: 'invalid' })
    expect(tradesOf({ trades: ['trade', null] })).toMatchObject({ trades: [], skipped: 2, buyShare: undefined })
    expect(tradesOf({ trades: 'none' })).toBeUndefined()
    expect(onchainOf([7, { fromAddress: '0xa', toAddress: '0xb' }])).toMatchObject({
      skipped: 1,
      transfers: [
        { from: '0xa', amount: undefined, asset: undefined, usd: undefined, at: undefined, txHash: undefined },
      ],
    })
    expect(onchainOf({})).toBeUndefined()
    expect(
      orderbookOf({
        bids: 'none',
        asks: [
          [0, 1],
          ['x', 1],
        ],
        provenance: 'DERIVED',
      }),
    ).toMatchObject({
      source: 'observed',
      skipped: 2,
      bidTotal: 0,
    })
    expect(() => replayFrom({ symbol: 'BTC-USDT', timestamps: 'none' })).toThrow(TypeError)
    expect(() => replayFrom('replay')).toThrow(TypeError)
  })
})
