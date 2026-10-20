import type { HttpClient } from '@/shared/lib/http'

import { candlesFrom, type Candle, type CandleInterval, type FocusWindow } from '../model/candle'
import { detailOf } from '../model/comparison'
import { fundingHistoryFrom, type FundingHistory } from '../model/funding'
import { fusedQuoteFrom, type FusedQuote } from '../model/quote'
import { tickersFrom, type Ticker } from '../model/ticker'
import { watchlistFrom, type Watchlist } from '../model/watchlist'
import { candleRowsOf, fusedSnapshotOf, tickerRowsOf, watchlistOf } from './dto'
import { marketEndpoints } from './endpoints'
import { FUNDING_HOURS } from './refresh-policy'

/** The fused price of `symbol` across all sources (no `sources` filter, so every source is shown). */
export function fetchFusedQuote(http: HttpClient, symbol: string, signal: AbortSignal): Promise<FusedQuote> {
  return http.send(marketEndpoints.fusedPrice, {
    query: { symbol, source: 'fused' },
    signal,
    parse: (data) => {
      const snapshot = fusedSnapshotOf(data)
      const quote = fusedQuoteFrom(snapshot)
      if (quote === undefined) throw new TypeError('The fused snapshot has no usable price.')
      return { ...quote, detail: detailOf(snapshot) }
    },
  })
}

/** The last `limit` candles of fused prices for `symbol`, oldest first. */
export function fetchCandles(
  http: HttpClient,
  symbol: string,
  limit: number,
  interval: CandleInterval,
  signal: AbortSignal,
): Promise<Candle[]> {
  return http.send(marketEndpoints.candles, {
    query: { symbol, interval, source: 'fused', limit: String(limit) },
    signal,
    parse: (data) => candlesFrom(candleRowsOf(data)),
  })
}

/** Every tracked pair's latest price and 24-hour figures. */
export function fetchTickers(http: HttpClient, signal: AbortSignal): Promise<Ticker[]> {
  return http.send(marketEndpoints.tickers, { signal, parse: (data) => tickersFrom(tickerRowsOf(data)) })
}

/** The pairs the signed-in user follows. */
export function fetchWatchlist(http: HttpClient, signal: AbortSignal): Promise<Watchlist> {
  return http.send(marketEndpoints.watchlist, { signal, parse: (data) => watchlistFrom(watchlistOf(data)) })
}

/** The candles of `symbol` in a window around a moment, oldest first. */
export function fetchCandleWindow(
  http: HttpClient,
  symbol: string,
  interval: CandleInterval,
  window: FocusWindow,
  signal: AbortSignal,
): Promise<Candle[]> {
  return http.send(marketEndpoints.candleWindow, {
    params: { symbol },
    query: {
      interval,
      startTime: new Date(window.start).toISOString(),
      endTime: new Date(window.end).toISOString(),
      limit: String(window.limit),
    },
    signal,
    parse: (data) => candlesFrom(candleRowsOf(data)),
  })
}

/** The hourly funding and basis facts of `symbol` over the last thirty days. */
export function fetchFunding(http: HttpClient, symbol: string, signal: AbortSignal): Promise<FundingHistory> {
  return http.send(marketEndpoints.funding, {
    params: { symbol },
    query: { hours: String(FUNDING_HOURS), limit: String(FUNDING_HOURS) },
    signal,
    parse: fundingHistoryFrom,
  })
}
