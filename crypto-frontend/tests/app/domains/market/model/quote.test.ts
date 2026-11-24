import { describe, expect, it } from 'vitest'

import { decimalOf, fusedQuoteFrom, isNewer, type FusedQuote } from '@/domains/market/model'
import { isQuoteCurrent, quoteReferenceLabel, quoteUpdateFrom } from '@/domains/market/model/quote'

const snapshot = {
  symbol: 'BTC-USDT',
  price: 10_000,
  timestamp: '2026-10-18T02:05:00Z',
  sourcePrices: { okx: 10_010, binance: '9990', bitget: 'n/a', zero: 0 },
  sourceTrust: { okx: 1, binance: 0.5 },
  sourceRollingTrust: { okx: {}, binance: {}, kraken: {}, bitget: {} },
  sourceEventTimes: { okx: 1_760_753_099_000, binance: '2026-10-18T02:04:59Z' },
}

describe('decimalOf', () => {
  it('reads numbers, numeric strings and typed BigDecimals [A-R7-19]', () => {
    expect(decimalOf(67412.5)).toBe(67412.5)
    expect(decimalOf(' 67412.50 ')).toBe(67412.5)
    expect(decimalOf('-1.5e3')).toBe(-1500)
    expect(decimalOf(['java.math.BigDecimal', 67412.5])).toBe(67412.5)
    expect(decimalOf(['java.math.BigDecimal', '0.62'])).toBe(0.62)
  })

  it('reads nothing else, and never a non-finite number', () => {
    expect(decimalOf(Number.NaN)).toBeUndefined()
    expect(decimalOf(Number.POSITIVE_INFINITY)).toBeUndefined()
    expect(decimalOf('12abc')).toBeUndefined()
    expect(decimalOf('1e999')).toBeUndefined()
    expect(decimalOf('')).toBeUndefined()
    expect(decimalOf([1, 2, 3])).toBeUndefined()
    expect(decimalOf(null)).toBeUndefined()
    expect(decimalOf(true)).toBeUndefined()
    expect(decimalOf({ value: 1 })).toBeUndefined()
  })
})

describe('fusedQuoteFrom', () => {
  it('places each priced source at its offset in bps and reads its trust state', () => {
    const quote = fusedQuoteFrom(snapshot)
    expect(quote).toEqual({
      symbol: 'BTC-USDT',
      price: 10_000,
      at: Date.parse('2026-10-18T02:05:00Z'),
      sources: [
        {
          name: 'binance',
          price: 9990,
          offsetBps: (9990 / 10_000 - 1) * 10_000,
          trust: 0.5,
          state: 'down-weighted',
          observedAt: Date.parse('2026-10-18T02:04:59Z'),
        },
        {
          name: 'okx',
          price: 10_010,
          offsetBps: (10_010 / 10_000 - 1) * 10_000,
          trust: 1,
          state: 'adopted',
          observedAt: 1_760_753_099_000,
        },
      ],
      excluded: ['bitget', 'kraken'],
      availability: 'UNKNOWN',
      generatedAt: undefined,
      validUntil: undefined,
    })
  })

  it('treats a source without a trust value as adopted, and says the trust is unknown', () => {
    const quote = fusedQuoteFrom({ ...snapshot, sourceTrust: undefined, sourceEventTimes: null })
    expect(quote?.sources.map((source) => [source.name, source.trust, source.state, source.observedAt])).toEqual([
      ['binance', undefined, 'adopted', undefined],
      ['okx', undefined, 'adopted', undefined],
    ])
  })

  it('reads the five-minute change in percent, and leaves it unknown when unreadable [A-R7-20]', () => {
    expect(fusedQuoteFrom({ ...snapshot, changePercent: -1.25 })?.change5m).toBe(-1.25)
    expect(fusedQuoteFrom({ ...snapshot, changePercent: '0.82' })?.change5m).toBe(0.82)
    expect(fusedQuoteFrom({ ...snapshot, changePercent: 'n/a' })?.change5m).toBeUndefined()
    expect(fusedQuoteFrom(snapshot)?.change5m).toBeUndefined()
  })

  it('has no quote without a usable fused price', () => {
    expect(fusedQuoteFrom({ ...snapshot, price: 0 })).toBeUndefined()
    expect(fusedQuoteFrom({ ...snapshot, price: 'unknown' })).toBeUndefined()
  })

  it('leaves the time unknown when the snapshot has none or an unreadable one', () => {
    expect(fusedQuoteFrom({ ...snapshot, timestamp: 'yesterday' })?.at).toBeUndefined()
    expect(fusedQuoteFrom({ ...snapshot, timestamp: null })?.at).toBeUndefined()
    expect(fusedQuoteFrom({ ...snapshot, timestamp: 1_760_753_100_000 })?.at).toBe(1_760_753_100_000)
    expect(fusedQuoteFrom({ ...snapshot, sourcePrices: [1, 2], sourceRollingTrust: 'x' })).toMatchObject({
      sources: [],
      excluded: [],
    })
  })
})

const at = (time: number | undefined): FusedQuote => ({
  symbol: 'BTC-USDT',
  price: 1,
  at: time,
  change5m: undefined,
  sources: [],
  excluded: [],
})

describe('isNewer', () => {
  it('never lets an older or undated snapshot replace a dated one [A-R7-12] [A-R7-21]', () => {
    expect(isNewer(at(2), undefined)).toBe(true)
    expect(isNewer(at(2), at(undefined))).toBe(true)
    expect(isNewer(at(2), at(1))).toBe(true)
    expect(isNewer(at(1), at(1))).toBe(true)
    expect(isNewer(at(1), at(2))).toBe(false)
    expect(isNewer(at(undefined), at(1))).toBe(false)
  })

  it('orders by calculation time even when a withdrawal has no priced event time', () => {
    const withdrawn = quoteUpdateFrom({ symbol: 'BTC-USDT', price: null, availability: 'UNAVAILABLE', generatedAt: 20 })
    if (withdrawn === undefined) throw new Error('withdrawal expected')
    expect(isNewer(withdrawn, { ...at(100), generatedAt: 10 })).toBe(true)
    expect(isNewer({ ...at(200), generatedAt: 10 }, withdrawn)).toBe(false)
    expect(isNewer(at(200), withdrawn)).toBe(false)
    expect(isNewer({ ...at(200), generatedAt: 30 }, withdrawn)).toBe(true)
  })
})

describe('quote availability', () => {
  it('accepts versioned withdrawals, rejecting malformed control frames', () => {
    expect(
      quoteUpdateFrom({ symbol: 'BTC-USDT', price: null, availability: 'UNAVAILABLE', generatedAt: 20 }),
    ).toMatchObject({ price: undefined, availability: 'UNAVAILABLE', generatedAt: 20 })
    for (const generatedAt of [undefined, 0, -1, true, '20', 0.5, Number.POSITIVE_INFINITY]) {
      expect(
        quoteUpdateFrom({ symbol: 'BTC-USDT', price: null, availability: 'UNAVAILABLE', generatedAt }),
      ).toBeUndefined()
    }
    expect(
      quoteUpdateFrom({ symbol: 'BTC-USDT', price: null, availability: 'AVAILABLE', generatedAt: 20 }),
    ).toBeUndefined()
  })

  it('requires a verified deadline and stops being current exactly at it', () => {
    const quote = fusedQuoteFrom({
      ...snapshot,
      timestamp: 10,
      availability: 'AVAILABLE',
      generatedAt: 10,
      validUntil: 30,
    })
    if (quote === undefined) throw new Error('quote expected')
    expect(isQuoteCurrent(quote, 29)).toBe(true)
    expect(isQuoteCurrent(quote, 30)).toBe(false)
    expect(isQuoteCurrent({ ...quote, at: undefined }, 29)).toBe(false)
    expect(isQuoteCurrent({ ...quote, generatedAt: undefined }, 29)).toBe(false)
    expect(isQuoteCurrent({ ...quote, validUntil: undefined }, 29)).toBe(false)
    expect(isQuoteCurrent({ ...quote, availability: 'UNKNOWN' }, 29)).toBe(false)
    expect(quoteReferenceLabel(quote)).toBeUndefined()
    expect(quoteReferenceLabel({ ...quote, availability: 'UNAVAILABLE' })).toContain('上次快照')
    expect(
      quoteReferenceLabel({
        ...quote,
        availability: 'UNAVAILABLE',
        detail: {
          origin: 'historical',
          confidence: undefined,
          pricedSources: undefined,
          selectedSources: undefined,
          weights: new Map(),
          trust: new Map(),
          rollingTrust: new Map(),
          exclusionTrust: undefined,
        },
      }),
    ).toContain('历史参考价')
  })

  it('uses the same version and deadline boundaries as the trading quote port', () => {
    const cases = [
      { name: 'complete', generatedAt: 10, timestamp: 10, validUntil: 30, current: true },
      { name: 'missing generation', generatedAt: undefined, timestamp: 10, validUntil: 30, current: false },
      { name: 'zero generation', generatedAt: 0, timestamp: 10, validUntil: 30, current: false },
      { name: 'negative generation', generatedAt: -1, timestamp: 10, validUntil: 30, current: false },
      { name: 'fractional generation', generatedAt: 10.5, timestamp: 10, validUntil: 30, current: false },
      { name: 'string generation', generatedAt: '10', timestamp: 10, validUntil: 30, current: false },
      { name: 'deadline equals observation', generatedAt: 10, timestamp: 30, validUntil: 30, current: false },
      { name: 'deadline before observation', generatedAt: 10, timestamp: 31, validUntil: 30, current: false },
      { name: 'deadline equals generation', generatedAt: 30, timestamp: 10, validUntil: 30, current: false },
      { name: 'deadline before generation', generatedAt: 31, timestamp: 10, validUntil: 30, current: false },
      { name: 'deadline reached', generatedAt: 10, timestamp: 10, validUntil: 29, current: false },
      { name: 'forward event within deadline', generatedAt: 29, timestamp: 30, validUntil: 40, current: true },
    ]
    for (const candidate of cases) {
      const quote = fusedQuoteFrom({ ...snapshot, ...candidate, availability: 'AVAILABLE' })
      expect({ name: candidate.name, current: quote !== undefined && isQuoteCurrent(quote, 29) }).toEqual({
        name: candidate.name,
        current: candidate.current,
      })
    }
  })
})
