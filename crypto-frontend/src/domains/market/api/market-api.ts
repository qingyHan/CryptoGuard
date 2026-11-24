import type { HttpClient } from '@/shared/lib/http'

import { candlesFrom, type Candle, type CandleInterval, type FocusWindow } from '../model/candle'
import { detailOf } from '../model/comparison'
import { fundingHistoryFrom, type FundingHistory } from '../model/funding'
import { quoteUpdateFrom, type QuoteUpdate } from '../model/quote'
import { tickersFrom, type Ticker } from '../model/ticker'
import { normalizeSymbol } from '../model/symbol'
import { watchlistFrom, type Watchlist } from '../model/watchlist'
import {
  addedSymbolOf,
  candleRowsOf,
  fusedSnapshotOf,
  quoteCurrenciesOf,
  selectedSymbolsOf,
  tickerRowsOf,
  watchlistOf,
} from './dto'
import { marketEndpoints } from './endpoints'
import { FUNDING_HOURS } from './refresh-policy'

/** The fused price of `symbol` across all sources (no `sources` filter, so every source is shown). */
export function fetchFusedQuote(http: HttpClient, symbol: string, signal: AbortSignal): Promise<QuoteUpdate> {
  return http.send(marketEndpoints.fusedPrice, {
    query: { symbol, source: 'fused' },
    signal,
    parse: (data) => {
      const snapshot = fusedSnapshotOf(data)
      const quote = quoteUpdateFrom(snapshot)
      if (quote === undefined)
        throw new TypeError('The fused snapshot has neither a usable price nor a versioned withdrawal.')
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

/** Followed pairs as the backend lists them, normalized, each once. */
const followedOf = (data: unknown): string[] => [
  ...new Set(
    selectedSymbolsOf(data).flatMap((value) => {
      const symbol = typeof value === 'string' ? normalizeSymbol(value) : undefined
      return symbol === undefined ? [] : [symbol]
    }),
  ),
]

/** Replaces the followed pairs with `symbols`, in that order; answers with what the backend now holds. */
export function saveWatchlist(http: HttpClient, symbols: readonly string[]): Promise<string[]> {
  return http.send(marketEndpoints.saveWatchlist, { body: { symbols }, parse: followedOf })
}

export interface CustomPair {
  /** The pair as the backend settled on it. */
  symbol: string
  /** What the backend now holds as followed, the new pair included. */
  followed: string[]
}

/** Checks and follows a pair someone typed, quoted in `quote` when they chose one. */
export function addCustomPair(http: HttpClient, symbol: string, quote: string | undefined): Promise<CustomPair> {
  return http.send(marketEndpoints.addCustomPair, {
    body: quote === undefined ? { symbol } : { symbol, quoteCurrency: quote },
    parse: (data) => {
      const raw = addedSymbolOf(data)
      const added = typeof raw === 'string' ? normalizeSymbol(raw) : undefined
      if (added === undefined) throw new TypeError('The custom pair answer names no pair.')
      return { symbol: added, followed: followedOf(data) }
    },
  })
}

/** The quote currencies a typed pair may be quoted in. */
export function fetchQuoteCurrencies(http: HttpClient, signal: AbortSignal): Promise<string[]> {
  return http.send(marketEndpoints.quoteCurrencies, { signal, parse: quoteCurrenciesOf })
}
