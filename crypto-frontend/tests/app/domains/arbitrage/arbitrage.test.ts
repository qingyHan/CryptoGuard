import { describe, expect, it } from 'vitest'

import {
  arbitrageQueryOf,
  arbitrageSearchOf,
  byNet,
  costText,
  exchangeName,
  frequencyText,
  grossOf,
  hasBreakdown,
  matches,
  mergeLive,
  netOf,
  netStats,
  opportunityFromPush,
  type ArbitrageQuery,
  type Opportunity,
} from '@/domains/arbitrage'
import { opportunityFrom } from '@/domains/arbitrage/model/opportunity'
import { snapshotFrom } from '@/domains/arbitrage/model/snapshot'
import { requestParams } from '@/domains/arbitrage/model/query'
import { sample } from '@test/fixtures/samples'

/** The `data` of a sample. */
function dataOf(
  name: 'arbitrage/opportunities.ok' | 'arbitrage/opportunities.empty' | 'arbitrage/opportunities.captured',
): unknown {
  const { body } = sample(name)
  if (typeof body !== 'object' || body === null || !('data' in body)) throw new TypeError(`${name} has no data.`)
  return body.data
}

/** A read row with only `fields` set (besides its pair). */
function row(fields: Readonly<Record<string, unknown>>): Opportunity {
  const item = opportunityFrom({ symbol: 'BTC-USDT', ...fields })
  if (item === undefined) throw new TypeError('The row was not read.')
  return item
}

/** A pushed event as the backend sends it (`ArbitrageAlertEvent`), with `fields` over a plain one. */
const push = (fields: Readonly<Record<string, unknown>>): unknown => ({
  tenantId: 1,
  symbol: 'ETH-USDT',
  detectedAt: 1_792_749_000_000,
  highExchange: 'okx',
  highPrice: 2648.2,
  lowExchange: 'bybit',
  lowPrice: 2632.4,
  spread: 15.8,
  spreadPct: 0.006,
  durationMs: 1200,
  exchangeCount: 3,
  sourceType: 'independent_job',
  sourceLabel: '独立套利作业',
  ...fields,
})

const QUERY: ArbitrageQuery = { symbol: undefined, exchange: undefined, route: undefined, minNet: 0, hours: 24 }

describe('arbitrage · reading a window', () => {
  it('reads a window captured from the live stack: gross spreads of the independent job, net after the assumed cost', () => {
    const snapshot = snapshotFrom(dataOf('arbitrage/opportunities.captured'))
    expect(snapshot.items).toHaveLength(5)
    for (const item of snapshot.items) {
      // The running backend sends neither the spread's basis nor a confidence for these rows.
      expect(item).toMatchObject({
        sourceType: 'independent_job',
        basis: undefined,
        confidence: undefined,
        live: false,
      })
      expect(item.route?.low).toMatch(/^[a-z]+$/)
      expect(grossOf(item)).toBe(item.spreadPct)
      expect(netOf(item)).toBeCloseTo((item.spreadPct ?? 0) - 0.25)
    }
    expect(snapshot.items[0]).toMatchObject({
      symbol: 'BNB-USDT',
      route: { low: 'bybit', high: 'okx' },
      low: { exchange: 'bybit', price: 738.24 },
      high: { exchange: 'okx', price: 738.4 },
    })
    expect(exchangeName(snapshot.items[0]?.route?.low)).toBe('Bybit')
    expect(snapshot.summary).toMatchObject({ total: 5, last24h: 5, activeSymbols: 2 })
    expect(snapshot.independent).toEqual({ enabled: true, count: 5, recent: true })
    expect(snapshot.mainline).toEqual({ enabled: true, count: 0, recent: false })
  })

  it('reads the opportunities, routes, pairs and source health of a window', () => {
    const snapshot = snapshotFrom(dataOf('arbitrage/opportunities.ok'))
    expect(snapshot.items.map((item) => item.symbol)).toEqual(['BTC-USDT', 'ETH-USDT', 'SOL-USDT', 'BNB-USDT'])
    expect(snapshot.items[0]).toMatchObject({
      route: { low: 'okx', high: 'binance' },
      sourceType: 'mainline_alert',
      basis: 'NET',
      confidence: 0.77,
      low: { exchange: 'okx', price: 67198.3 },
      high: { exchange: 'binance', price: 67480.1 },
      detectedAt: Date.parse('2026-10-23T09:58:00Z'),
      live: false,
    })
    expect(snapshot.items[2]?.sources.map((source) => source.type)).toEqual(['independent_job', 'mainline_alert'])
    // Each basis apart: the mainline route is net only, the independent job's gross only [FR-23→M93].
    expect(snapshot.routes[0]).toEqual({
      route: { low: 'okx', high: 'binance' },
      count: 1,
      gross: { avgPct: undefined, maxPct: undefined },
      net: { avgPct: 0.42, maxPct: 0.42 },
    })
    expect(snapshot.routes[1]).toEqual({
      route: { low: 'bybit', high: 'okx' },
      count: 1,
      gross: { avgPct: 0.6, maxPct: 0.6 },
      net: { avgPct: undefined, maxPct: undefined },
    })
    expect(snapshot.symbols[1]).toEqual({
      symbol: 'ETH-USDT',
      count: 1,
      gross: { avgPct: 0.6, maxPct: 0.6 },
      net: { avgPct: undefined, maxPct: undefined },
    })
    expect(snapshot.independent).toEqual({ enabled: true, count: 3, recent: true })
    expect(snapshot.summary).toEqual({
      total: 4,
      last24h: 4,
      activeSymbols: 4,
      gross: { avgPct: 0.36666666666666664, maxPct: 0.6 },
      net: { avgPct: 0.42, maxPct: 0.42 },
      latestAt: Date.parse('2026-10-23T09:58:00Z'),
    })
  })

  it('reads the spreads of an empty window as unknown, whether the backend leaves them out or writes null [FR-23→M93]', () => {
    const empty = snapshotFrom(dataOf('arbitrage/opportunities.empty'))
    expect(empty.summary).toMatchObject({
      total: 0,
      gross: { avgPct: undefined, maxPct: undefined },
      net: { avgPct: undefined, maxPct: undefined },
      latestAt: undefined,
    })
    expect(empty.independent).toEqual({ enabled: false, count: 0, recent: false })
    const written = snapshotFrom({
      items: [],
      topRoutes: [],
      topSymbols: [],
      summary: { total_alerts: 0, net_avg_spread_pct: null, net_max_spread_pct: null, latest_detected_at: null },
    })
    expect(written.summary).toMatchObject({
      total: 0,
      gross: { avgPct: undefined, maxPct: undefined },
      net: { avgPct: undefined, maxPct: undefined },
    })
    expect(written.independent).toEqual({ enabled: undefined, count: undefined, recent: undefined })
  })

  it('refuses a response without its three lists, and leaves out rows without a pair or a route', () => {
    for (const data of [null, [], 'text', { items: [], topRoutes: [] }, { items: {}, topRoutes: [], topSymbols: [] }]) {
      expect(() => snapshotFrom(data)).toThrow(TypeError)
    }
    const snapshot = snapshotFrom({
      items: [{ symbol: '  ' }, 'row', { symbol: 'btc_usdt', route: 'OKX -> Binance' }],
      topRoutes: [{ route: 'OKX -> Binance' }, { low_exchange: 'OKX', high_exchange: 'Binance', alert_count: 2.5 }],
      topSymbols: [{ alert_count: 1 }, { symbol: 'ETH-USDT', alert_count: -1 }],
    })
    expect(snapshot.items).toHaveLength(1)
    expect(snapshot.items[0]).toMatchObject({ symbol: 'BTC-USDT', route: { low: 'OKX', high: 'Binance' } })
    expect(snapshot.routes).toEqual([
      {
        route: { low: 'OKX', high: 'Binance' },
        count: undefined,
        gross: { avgPct: undefined, maxPct: undefined },
        net: { avgPct: undefined, maxPct: undefined },
      },
    ])
    expect(snapshot.symbols).toEqual([
      {
        symbol: 'ETH-USDT',
        count: undefined,
        gross: { avgPct: undefined, maxPct: undefined },
        net: { avgPct: undefined, maxPct: undefined },
      },
    ])
  })

  it('reads a confidence outside 0–1 and a route without both ends as unknown', () => {
    expect(row({ confidence: 1.5 }).confidence).toBeUndefined()
    expect(row({ route: 'OKX ->' }).route).toBeUndefined()
    expect(row({ low_exchange: 'OKX' }).route).toBeUndefined()
  })
})

describe('arbitrage · how often', () => {
  it('counts the opportunities of the chosen window, not the last 24 hours [E-A7-01]', () => {
    const { summary } = snapshotFrom({
      items: [],
      topRoutes: [],
      topSymbols: [],
      summary: { total_alerts: 48, alerts_last_24h: 3 },
    })
    expect(frequencyText(summary.total, 24)).toBe('2.0 次/h')
    expect(frequencyText(summary.total, 168)).toBe('6.9 次/天')
  })

  it('says unknown for a count that is not whole and non-negative [E-A7-02]', () => {
    for (const total of [1.5, -1, null, false, '3x']) {
      const { summary } = snapshotFrom({ items: [], topRoutes: [], topSymbols: [], summary: { total_alerts: total } })
      expect(frequencyText(summary.total, 24)).toBe('—')
    }
  })

  it('says 0.0 a day for no opportunity at all [E-A7-03]', () => {
    expect(frequencyText(0, 24)).toBe('0.0 次/天')
  })
})

describe('arbitrage · costs', () => {
  it('never charges a main-pipeline spread twice; an independent 0.6 gross is 0.35 net [E-A7-33]', () => {
    const { items } = snapshotFrom(dataOf('arbitrage/opportunities.ok'))
    const [mainline, independent, merged] = items
    if (mainline === undefined || independent === undefined || merged === undefined) throw new TypeError('rows')
    expect(netOf(mainline)).toBe(0.42)
    expect(netOf(row({ spread_pct: 0.42, spread_basis: 'NET', source_type: 'mainline_alert' }))).toBe(0.42)
    expect(netOf(independent)).toBeCloseTo(0.35)
    // A merged row keeps the gross spread of its independent source and is charged the cost.
    expect(netOf(merged)).toBeCloseTo(0.05)
    expect(grossOf(mainline)).toBe(0.67)
    expect(hasBreakdown(mainline)).toBe(true)
    expect(hasBreakdown(independent)).toBe(false)
  })

  it('has no net spread for a row without one, and keeps a net of 0 [E-A7-34]', () => {
    expect(netOf(row({}))).toBeUndefined()
    expect(netOf(row({ net_spread_pct: 0 }))).toBe(0)
  })

  it('names the parts of the round-trip cost that are given [E-A7-35]', () => {
    expect(costText(row({ buy_leg_fee_pct: 0.1, sell_leg_fee_pct: 0.1, slippage_buffer_pct: 0.05 }))).toBe(
      '往返成本 = 买腿费 0.100% + 卖腿费 0.100% + 滑点 0.050%',
    )
    expect(costText(row({ sell_leg_fee_pct: 0.08 }))).toBe('往返成本 = 卖腿费 0.080%')
    expect(costText(row({}))).toBe('往返成本')
  })

  it('averages the known net spreads only, and has none when no net is known [E-A7-09]', () => {
    expect(netStats([row({ net_spread_pct: 0.4 }), row({ net_spread_pct: 0 }), row({})])).toEqual({
      mean: 0.2,
      max: 0.4,
    })
    expect(netStats([row({}), row({ spread_pct: 'x' })])).toBeUndefined()
  })

  it('sorts unknown net spreads as the smallest [E-A7-10]', () => {
    const rows = [row({ net_spread_pct: 0.3 }), row({}), row({ net_spread_pct: -0.1 }), row({})]
    expect(rows.toSorted(byNet('asc')).map(netOf)).toEqual([undefined, undefined, -0.1, 0.3])
    expect(rows.toSorted(byNet('desc')).map(netOf)).toEqual([0.3, -0.1, undefined, undefined])
  })
})

describe('arbitrage · pushed opportunities', () => {
  it('drops an event without a finite spread [E-A7-05]', () => {
    for (const spreadPct of [undefined, null, '', ' ', false, [], Infinity, '1e999']) {
      expect(opportunityFromPush(push({ spreadPct }))).toBeUndefined()
    }
    expect(opportunityFromPush(push({ symbol: undefined }))).toBeUndefined()
    expect(opportunityFromPush('text')).toBeUndefined()
  })

  it('keeps a real 0: a price of 0 is 0, a missing price stays unknown [E-A7-06]', () => {
    const item = opportunityFromPush(push({ lowPrice: 0, highPrice: null, spreadPct: 0 }))
    expect(item?.low.price).toBe(0)
    expect(item?.high.price).toBeUndefined()
    expect(item?.spreadPct).toBe(0)
  })

  it('reads the ratio the backend pushes as a percentage; there are no snake_case fields [E-A7-07→M64] [E-A7-36→M64]', () => {
    expect(opportunityFromPush(push({ spreadPct: 0.005 }))?.spreadPct).toBeCloseTo(0.5)
    expect(opportunityFromPush(push({ spreadPct: 0.0025 }))?.spreadPct).toBeCloseTo(0.25)
    // The backend never sends spread_pct in a push: it is not read.
    expect(opportunityFromPush(push({ spreadPct: undefined, spread_pct: 0.3 }))).toBeUndefined()
  })

  it('is from the independent job unless the event says otherwise, unknown kinds included [E-A7-08→M68]', () => {
    const plain = opportunityFromPush(push({ sourceType: undefined, sourceLabel: undefined }))
    expect(plain).toMatchObject({
      sourceType: 'independent_job',
      sourceLabel: '独立套利作业',
      basis: 'GROSS',
      live: true,
    })
    expect(plain === undefined ? undefined : netOf(plain)).toBeCloseTo(0.35)
    const other = opportunityFromPush(push({ sourceType: 'rest_shape', sourceLabel: undefined }))
    expect(other).toMatchObject({ sourceType: 'rest_shape', sourceLabel: undefined, basis: undefined })
    expect(other === undefined ? undefined : netOf(other)).toBeCloseTo(0.6)
  })

  it('reads a main-pipeline push’s net spread, and one without a spread as carrying none [E-A7-08→M68]', () => {
    // FR-38: the backend pushes the net spread the pipeline writes; an alert without one has no spreadPct.
    const fixed = opportunityFromPush(push({ sourceType: 'mainline_alert', spreadPct: 0.0042 }))
    expect(fixed).toMatchObject({ sourceType: 'mainline_alert', basis: 'NET', spreadMissing: false, live: true })
    expect(fixed === undefined ? undefined : netOf(fixed)).toBeCloseTo(0.42)
    const mainline = opportunityFromPush(
      push({ sourceType: 'mainline_alert', sourceLabel: '主链实时套利预警', spreadPct: undefined }),
    )
    expect(mainline).toMatchObject({ sourceType: 'mainline_alert', basis: 'NET', spreadMissing: true, live: true })
    expect(mainline?.spreadPct).toBeUndefined()
    expect(mainline === undefined ? undefined : netOf(mainline)).toBeUndefined()
    // A pushed 0 is a real 0 now, whichever the source.
    expect(opportunityFromPush(push({ sourceType: 'mainline_alert', spreadPct: 0 }))?.spreadMissing).toBe(false)
    expect(opportunityFromPush(push({ spreadPct: 0 }))?.spreadMissing).toBe(false)
  })

  it('keeps a read spread when the push of the same opportunity carries none [E-A7-27→M68]', () => {
    const read = row({
      route: 'okx -> binance',
      detected_at: '2026-10-23T09:50:00',
      spread_pct: 0.42,
      spread_basis: 'NET',
    })
    const pushed = opportunityFromPush(
      push({
        symbol: 'BTC-USDT',
        lowExchange: 'okx',
        highExchange: 'binance',
        detectedAt: Date.parse('2026-10-23T09:50:00Z'),
        sourceType: 'mainline_alert',
        spreadPct: undefined,
      }),
    )
    if (pushed === undefined) throw new TypeError('push')
    expect(pushed.key).toBe(read.key)
    const [merged] = mergeLive([read], [pushed])
    expect(merged === undefined ? undefined : netOf(merged)).toBeCloseTo(0.42)
    expect(merged?.live).toBe(true)
    // With no read copy, the row stays without a spread.
    const [alone] = mergeLive([], [pushed])
    expect(alone?.spreadMissing).toBe(true)
  })

  it('replaces a read row with the pushed copy of the same opportunity, newest first, 120 at most [E-A7-27→M68]', () => {
    const read = row({ route: 'bybit -> okx', detected_at: '2026-10-23T09:50:00', spread_pct: 0.5 })
    const pushed = opportunityFromPush(
      push({ symbol: 'BTC-USDT', detectedAt: Date.parse('2026-10-23T09:50:00Z'), spreadPct: 0.02 }),
    )
    if (pushed === undefined) throw new TypeError('push')
    expect(pushed.key).toBe(read.key)
    const merged = mergeLive([read, row({ detected_at: '2026-10-23T08:00:00' })], [pushed])
    expect(merged).toHaveLength(2)
    expect(merged[0]?.spreadPct).toBeCloseTo(2)
    const many = Array.from({ length: 130 }, (_, index) => row({ detected_at: index * 60 + 1_792_000_000 }))
    expect(mergeLive(many, [pushed])).toHaveLength(120)
  })
})

describe('arbitrage · conditions', () => {
  it('reads conditions from the address and writes back only what differs from the default', () => {
    expect(arbitrageQueryOf({})).toEqual(QUERY)
    const query = arbitrageQueryOf({
      symbol: 'eth_usdt',
      buy: 'OKX',
      sell: 'Binance',
      exchange: 'bybit',
      min: '0.2',
      hours: '72',
    })
    expect(query).toEqual({
      symbol: 'ETH-USDT',
      exchange: undefined,
      route: { low: 'okx', high: 'binance' },
      minNet: 0.2,
      hours: 72,
    })
    expect(arbitrageSearchOf(query)).toEqual({
      symbol: 'ETH-USDT',
      exchange: undefined,
      buy: 'okx',
      sell: 'binance',
      min: '0.2',
      hours: '72',
    })
    expect(arbitrageSearchOf(QUERY)).toEqual({
      symbol: undefined,
      exchange: undefined,
      buy: undefined,
      sell: undefined,
      min: undefined,
      hours: undefined,
    })
    expect(
      arbitrageQueryOf({ symbol: '比特币', exchange: 'O K X', buy: 'OKX', sell: 'OKX', min: '-1', hours: '12' }),
    ).toEqual(QUERY)
    expect(arbitrageQueryOf({ min: '11' }).minNet).toBe(0)
  })

  it('writes exchanges in lower case, as the backend stores and matches them, and shows their names', () => {
    expect(arbitrageQueryOf({ exchange: 'OKX' }).exchange).toBe('okx')
    expect(requestParams(arbitrageQueryOf({ exchange: 'Binance' }))).toMatchObject({ exchange: 'binance' })
    expect(requestParams(arbitrageQueryOf({ buy: 'OKX', sell: 'Bybit' }))).toMatchObject({ exchange: 'okx' })
    expect(exchangeName('okx')).toBe('OKX')
    expect(exchangeName('BINANCE')).toBe('Binance')
    expect(exchangeName('bybit')).toBe('Bybit')
    expect(exchangeName('kraken')).toBe('kraken')
    expect(exchangeName(undefined)).toBe('—')
  })

  it('asks for 120 rows and leaves out a minimum of 0 [E-A7-14] [E-A7-15]', () => {
    expect(requestParams(QUERY)).toEqual({ recentHours: '24', limit: '120' })
    expect(requestParams({ ...QUERY, minNet: 0.25, symbol: 'BTC-USDT', exchange: 'okx', hours: 6 })).toEqual({
      recentHours: '6',
      limit: '120',
      symbol: 'BTC-USDT',
      exchange: 'okx',
      minSpreadPct: '0.25',
    })
    // The backend filters one exchange: a route is asked for by where it buys.
    expect(requestParams({ ...QUERY, route: { low: 'okx', high: 'binance' } })).toMatchObject({ exchange: 'okx' })
  })

  it('matches an exchange on either leg, a route on both, and the minimum on the net spread [E-A7-28→M64]', () => {
    const item = row({ low_exchange: 'OKX', high_exchange: 'Binance', net_spread_pct: 0.3 })
    expect(matches(item, { ...QUERY, exchange: 'okx' })).toBe(true)
    expect(matches(item, { ...QUERY, exchange: 'Binance' })).toBe(true)
    expect(matches(item, { ...QUERY, exchange: 'Bybit' })).toBe(false)
    expect(matches(item, { ...QUERY, route: { low: 'OKX', high: 'Binance' } })).toBe(true)
    expect(matches(item, { ...QUERY, route: { low: 'Binance', high: 'OKX' } })).toBe(false)
    expect(matches(item, { ...QUERY, symbol: 'ETH-USDT' })).toBe(false)
    expect(matches(item, { ...QUERY, minNet: 0.3 })).toBe(true)
    expect(matches(item, { ...QUERY, minNet: 0.31 })).toBe(false)
    expect(matches(row({}), { ...QUERY, minNet: 0.1 })).toBe(false)
  })
})
