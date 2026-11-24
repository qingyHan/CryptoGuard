import { describe, expect, it } from 'vitest'

import { tickerRowsOf, watchlistOf } from '@/domains/market/api/dto'
import { comparisonOf, detailOf, rollingTrustOf } from '@/domains/market/model/comparison'
import { fundingHistoryFrom } from '@/domains/market/model/funding'
import { fusedQuoteFrom, type FusedQuote, type FusedSnapshot } from '@/domains/market/model/quote'
import { normalizeSymbol } from '@/domains/market/model/symbol'
import { movesOf, tickersFrom, withPush } from '@/domains/market/model/ticker'
import { watchlistFrom } from '@/domains/market/model/watchlist'
import { sample } from '@test/fixtures/samples'

/** The `data` of an enveloped sample. */
function dataOf(name: Parameters<typeof sample>[0]): unknown {
  const { body } = sample(name)
  return typeof body === 'object' && body !== null && 'data' in body ? body.data : undefined
}

const pushed = (price: number, at: number | undefined, change5m?: number): FusedQuote => ({
  symbol: 'BTC-USDT',
  price,
  at,
  change5m,
  sources: [],
  excluded: [],
})

const btc = (): ReturnType<typeof tickersFrom>[number] => {
  const [first] = tickersFrom(tickerRowsOf(dataOf('market/list.ok')))
  if (first === undefined) throw new Error('BTC expected')
  return first
}

const snapshot = (overrides: Partial<FusedSnapshot> = {}): FusedSnapshot => {
  const data = dataOf('market/price.btc')
  if (typeof data !== 'object' || data === null) throw new Error('snapshot expected')
  return { symbol: 'BTC-USDT', price: 67412.5, ...data, ...overrides }
}

const quoteOf = (raw: FusedSnapshot): FusedQuote => {
  const quote = fusedQuoteFrom(raw)
  if (quote === undefined) throw new Error('quote expected')
  return quote
}

describe('normalizeSymbol, the one way a pair is written', () => {
  it.each([
    ['btc-usdt', 'BTC-USDT'],
    [' eth_btc ', 'ETH-BTC'],
    ['sol/usdc', 'SOL-USDC'],
    ['BTCUSDT', 'BTC-USDT'],
    ['ETHBTC', 'ETH-BTC'],
    ['PEPEFDUSD', undefined],
    ['', undefined],
    ['BTC-', undefined],
    ['BTC-USDT-X', undefined],
    ['BTC USDT', undefined],
  ])('reads %s as %s', (text, symbol) => {
    expect(normalizeSymbol(text)).toBe(symbol)
  })

  it('splits by a quote currency the backend offers, longest first', () => {
    expect(normalizeSymbol('PEPEFDUSD', ['FDUSD', 'USD'])).toBe('PEPE-FDUSD')
  })
})

describe('the market list [B-M7-14→M43]', () => {
  it('reads each pair once, leaving out rows without a positive price', () => {
    const tickers = tickersFrom([
      ...tickerRowsOf(dataOf('market/list.ok')),
      { symbol: 'btc_usdt', price: 1 },
      { symbol: 'XRP-USDT', price: 0 },
      { symbol: 'ADA-USDT', price: 'n/a' },
    ])
    expect(tickers.map((ticker) => ticker.symbol)).toEqual(['BTC-USDT', 'ETH-USDT', 'BNB-USDT', 'SOL-USDT'])
    expect(tickers[0]).toEqual({
      symbol: 'BTC-USDT',
      price: 67412.5,
      change24h: 0.82,
      high24h: 67890.1,
      low24h: 66120.4,
      volume24h: 5036.718,
      quoteVolume24h: 410676441.69,
      at: Date.parse('2026-10-18T02:05:00Z'),
      availability: 'UNKNOWN',
      generatedAt: undefined,
      validUntil: undefined,
    })
    expect(tickers[3]).toMatchObject({ change24h: undefined, high24h: undefined, volume24h: undefined })
  })

  it('takes an answer that is not a list as a failure, not as an empty market', () => {
    expect(() => tickerRowsOf(dataOf('market/list.invalid'))).toThrow(TypeError)
  })

  it('counts rises and falls, leaving unchanged and unknown pairs out [B-M7-13]', () => {
    expect(movesOf(tickersFrom(tickerRowsOf(dataOf('market/list.ok'))))).toEqual({ up: 1, down: 1 })
  })
})

describe('a pushed price on a list row', () => {
  it('takes a newer push’s price but keeps the list’s 24-hour change: a push only carries a five-minute one', () => {
    expect(withPush(btc(), pushed(67500, Date.parse('2026-10-18T02:06:00Z'), -0.4))).toMatchObject({
      price: 67500,
      change24h: 0.82,
    })
  })

  it('ignores an older push and one without a time', () => {
    const ticker = btc()
    expect(withPush(ticker, pushed(60000, Date.parse('2026-10-18T02:00:00Z')))).toBe(ticker)
    expect(withPush(ticker, pushed(60000, undefined))).toBe(ticker)
  })
})

describe('rolling trust, believed only when consistent [B-M7-06]', () => {
  const current = {
    status: 'CURRENT',
    score: 0.62,
    windowEnd: 1_000_000,
    evaluatedAt: 1_300_000,
    maxAgeMs: 300_000,
    effectiveFactor: 0.62,
  }

  it('keeps a current score, including one at the edge of its age and a real 0', () => {
    expect(rollingTrustOf(current)).toEqual({ status: 'current', score: 0.62, factor: 0.62, evaluatedAt: 1_300_000 })
    expect(rollingTrustOf({ ...current, score: 0, effectiveFactor: 0 })).toMatchObject({ status: 'current', score: 0 })
  })

  it.each([
    ['without a score', { score: undefined }],
    ['with a score that is not a number', { score: true, effectiveFactor: true }],
    ['evaluated before its window ended', { evaluatedAt: 900_000 }],
    ['older than its maximum age', { evaluatedAt: 1_300_001 }],
    ['with no maximum age', { maxAgeMs: 0 }],
    ['applied with another factor', { effectiveFactor: 1 }],
    ['scored above 1', { score: 1.2, effectiveFactor: 1.2 }],
  ])('calls a current score %s unknown', (_, overrides) => {
    expect(rollingTrustOf({ ...current, ...overrides })).toEqual({
      status: 'unknown',
      score: undefined,
      factor: undefined,
      evaluatedAt: undefined,
    })
  })

  it('keeps the reason of an unusable score and the neutral factor 1, never as a score', () => {
    expect(rollingTrustOf({ status: 'STALE', score: 0.4, effectiveFactor: 1, evaluatedAt: 1_300_000 })).toEqual({
      status: 'stale',
      score: undefined,
      factor: 1,
      evaluatedAt: 1_300_000,
    })
    expect(rollingTrustOf({ status: 'MISSING', effectiveFactor: 0.5 })).toMatchObject({
      status: 'missing',
      factor: undefined,
    })
    expect(rollingTrustOf({ status: 'WHATEVER', effectiveFactor: 1 })).toMatchObject({
      status: 'unknown',
      factor: undefined,
    })
  })
})

describe('the source comparison [B-M7-04] [B-M7-05]', () => {
  it('reads the origin, confidence and source counts of the REST snapshot', () => {
    expect(detailOf(snapshot())).toMatchObject({
      origin: 'fused',
      confidence: 0.93,
      pricedSources: 2,
      selectedSources: 3,
    })
    expect(detailOf(snapshot({ quoteOrigin: 'HISTORICAL_KLINE' })).origin).toBe('historical')
    expect(detailOf(snapshot({ quoteOrigin: 'SOURCE_SNAPSHOT' })).origin).toBe('single-source')
    expect(detailOf(snapshot({ quoteOrigin: undefined, confidence: 'high' }))).toMatchObject({
      origin: 'unknown',
      confidence: undefined,
    })
  })

  it('lists every source with its quote, weight, share and trust, and says why one was left out', () => {
    const raw = snapshot()
    const { rows } = comparisonOf(quoteOf(raw), detailOf(raw))
    expect(rows.map(({ name, state, weight }) => [name, state, weight])).toEqual([
      ['binance', 'adopted', 0.62],
      ['bybit', 'excluded', undefined],
      ['okx', 'down-weighted', 0.38],
    ])
    expect(rows[0]?.share).toBeCloseTo(0.62)
    expect(rows[1]).toMatchObject({ price: undefined, excludedBecause: '综合信任 0.15，不高于 0.2，未参与融合' })
    expect(rows[2]?.rollingTrust).toMatchObject({ status: 'current', score: 0.62 })
  })

  it('names the exclusion threshold only as the snapshot gives it [FR-25→M96]', () => {
    const raw = snapshot({ thresholds: { exclusionTrust: 0.3 } })
    expect(comparisonOf(quoteOf(raw), detailOf(raw)).rows[1]).toMatchObject({
      excludedBecause: '综合信任 0.15，不高于 0.3，未参与融合',
    })
    const silent = snapshot({ thresholds: undefined })
    expect(comparisonOf(quoteOf(silent), detailOf(silent)).rows[1]).toMatchObject({
      state: 'excluded',
      excludedBecause: '这次快照没有它的报价',
    })
  })

  it('takes the spread from the same quotes the rows show', () => {
    const raw = snapshot({ price: 100, sourcePrices: { binance: 100, okx: 110 } })
    const { spread } = comparisonOf(quoteOf(raw), detailOf(raw))
    expect(spread?.absolute).toBe(10)
    expect(spread?.percent).toBe(10)
  })

  it('has no spread with fewer than two quotes, and no weights without the REST detail', () => {
    const comparison = comparisonOf(quoteOf(snapshot({ sourcePrices: { binance: 67418.2 } })), undefined)
    expect(comparison.spread).toBeUndefined()
    expect(comparison.rows.every((row) => row.weight === undefined && row.share === undefined)).toBe(true)
  })
})

describe('the watchlist', () => {
  it('reads the followed pairs in order, each once, and the pairs to pick from', () => {
    const watchlist = watchlistFrom(watchlistOf(dataOf('user/symbols.ok')))
    expect(watchlist.selected).toEqual(['BTC-USDT', 'ETH-USDT', 'BNB-USDT', 'SOL-USDT'])
    expect(watchlist.available[0]).toEqual({ symbol: 'BTC-USDT', name: '比特币/USDT', base: 'BTC', quote: 'USDT' })
    expect(watchlist.maxSelectable).toBe(20)
  })

  it('drops pairs it cannot read and repeats, and falls back to the backend limit of 20 [A-T7-20→M69]', () => {
    expect(
      watchlistFrom({ selected: ['eth_usdt', 'ETH-USDT', 42, 'nonsense!'], available: [{}], maxSelectable: -1 }),
    ).toEqual({ selected: ['ETH-USDT'], available: [], maxSelectable: 20 })
  })

  it('names an offered pair by its symbol and its own currencies when the backend leaves them out', () => {
    const watchlist = watchlistFrom({
      selected: [],
      available: [{ symbol: 'pepe_usdc', displayName: '  ', quoteCurrency: 'usdc' }, 'BTC-USDT', null],
      maxSelectable: 5,
    })
    expect(watchlist).toEqual({
      selected: [],
      available: [{ symbol: 'PEPE-USDC', name: 'PEPE-USDC', base: 'PEPE', quote: 'USDC' }],
      maxSelectable: 5,
    })
  })

  it('takes an answer without a list of followed pairs as a failure [A-T7-20→M69]', () => {
    expect(() => watchlistOf({ availableSymbols: [] })).toThrow(TypeError)
  })
})

describe('funding and basis facts [B-M7-11]', () => {
  it('reads the latest fact and the hourly history oldest first, dropping facts without an hour', () => {
    const funding = fundingHistoryFrom(dataOf('market/funding.observed'))
    expect(funding.provenance).toBe('observed')
    expect(funding.count).toBe(4)
    expect(funding.latest).toMatchObject({
      bucketAt: Date.parse('2026-10-18T02:00:00Z'),
      intervalHours: 8,
      rate: 0.0001,
      basisRate: 0.00012,
      nextFundingAt: Date.parse('2026-10-18T08:00:00Z'),
      exchange: 'binance',
      source: 'premiumIndex',
    })
    expect(funding.latest?.annualized).toBeCloseTo(0.1095)
    expect(funding.history.map((fact) => [fact.bucketAt, fact.rate, fact.basisRate])).toEqual([
      [Date.parse('2026-10-18T00:00:00Z'), -0.00005, 0.0002],
      [Date.parse('2026-10-18T01:00:00Z'), 0, undefined],
      [Date.parse('2026-10-18T02:00:00Z'), 0.0001, 0.00012],
    ])
  })

  it('reads a fact observed from the exchange on the live stack, with its source as the backend names it', () => {
    const funding = fundingHistoryFrom(dataOf('market/funding.captured'))
    expect(funding.provenance).toBe('observed')
    expect(funding.count).toBe(1)
    expect(funding.latest).toMatchObject({
      bucketAt: Date.parse('2026-10-25T14:00:00Z'),
      intervalHours: 8,
      rate: 0.00007582,
      nextFundingAt: Date.parse('2026-10-25T16:00:00Z'),
      exchange: 'binance',
      source: 'binance-fapi/premiumIndex',
    })
    expect(funding.latest?.basisRate).toBeCloseTo(-0.000406178862)
    expect(funding.latest?.annualized).toBeCloseTo(0.0830229)
    expect(funding.history).toHaveLength(1)
  })

  it('reads a pair without samples as having none', () => {
    expect(fundingHistoryFrom(dataOf('market/funding.none'))).toEqual({
      provenance: 'none',
      latest: undefined,
      history: [],
      count: 0,
    })
  })

  it.each([
    ['a count that does not match its facts', dataOf('market/funding.inconsistent')],
    ['no symbol', { history: [], count: 0, provenance: 'NO_SAMPLE' }],
    ['a history that is not a list', { symbol: 'BTC-USDT', history: {}, count: 0, provenance: 'NO_SAMPLE' }],
    [
      'no samples but a latest fact',
      { symbol: 'BTC-USDT', history: [], count: 0, provenance: 'NO_SAMPLE', latest: {} },
    ],
    ['observed facts without a latest one', { symbol: 'BTC-USDT', history: [{}], count: 1, provenance: 'OBSERVED' }],
    ['a provenance it does not know', { symbol: 'BTC-USDT', history: [], count: 0, provenance: 'GUESSED' }],
  ])('takes an answer with %s as a failure, not as a state', (_, data) => {
    expect(() => fundingHistoryFrom(data)).toThrow(TypeError)
  })
})
