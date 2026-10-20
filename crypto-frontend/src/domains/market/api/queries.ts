import { queryOptions, skipToken } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import type { CandleInterval, FocusWindow } from '../model/candle'
import {
  fetchCandleWindow,
  fetchCandles,
  fetchFunding,
  fetchFusedQuote,
  fetchTickers,
  fetchWatchlist,
} from './market-api'
import {
  CANDLES_REFRESH_MS,
  FUNDING_REFRESH_MS,
  FUSED_PRICE_REFRESH_FALLBACK_MS,
  FUSED_PRICE_REFRESH_LIVE_MS,
  TICKERS_REFRESH_LIVE_MS,
} from './refresh-policy'

const marketKeys = {
  all: ['market'] as const,
  fusedPrice: (symbol: string) => [...marketKeys.all, 'fused-price', symbol] as const,
  candles: (symbol: string, limit: number, interval: CandleInterval) =>
    [...marketKeys.all, 'candles', symbol, interval, limit] as const,
  candleWindow: (symbol: string, interval: CandleInterval, at: number) =>
    [...marketKeys.all, 'candle-window', symbol, interval, at] as const,
  funding: (symbol: string) => [...marketKeys.all, 'funding', symbol] as const,
  tickers: () => [...marketKeys.all, 'tickers'] as const,
  watchlist: () => [...marketKeys.all, 'watchlist'] as const,
}

/**
 * The REST snapshot of the fused price of `symbol`. Realtime pushes are kept apart from it, in the
 * quote store (realtime/price-stream.ts); `live` says whether they are arriving, which sets how often
 * to ask.
 */
const fusedPriceQuery = (platform: Platform, symbol: string, live: boolean) =>
  queryOptions({
    queryKey: marketKeys.fusedPrice(symbol),
    queryFn: ({ signal }) => fetchFusedQuote(clientOf(platform.transport), symbol, signal),
    refetchInterval: live ? FUSED_PRICE_REFRESH_LIVE_MS : FUSED_PRICE_REFRESH_FALLBACK_MS,
    retry: false,
  })

/** The last `limit` candles of `symbol`; the forming candle is read again every 30 seconds. */
const candlesQuery = (platform: Platform, symbol: string, limit: number, interval: CandleInterval = '1m') =>
  queryOptions({
    queryKey: marketKeys.candles(symbol, limit, interval),
    queryFn: ({ signal }) => fetchCandles(clientOf(platform.transport), symbol, limit, interval, signal),
    refetchInterval: CANDLES_REFRESH_MS,
    retry: false,
  })

/**
 * The candles around a moment in the past; they do not change, so they are read once. Without a window
 * nothing is read, so the page can ask for live or past candles from one place.
 */
const candleWindowQuery = (
  platform: Platform,
  symbol: string,
  interval: CandleInterval,
  window: FocusWindow | undefined,
) =>
  queryOptions({
    queryKey: marketKeys.candleWindow(symbol, interval, window?.at ?? 0),
    queryFn:
      window === undefined
        ? skipToken
        : ({ signal }) => fetchCandleWindow(clientOf(platform.transport), symbol, interval, window, signal),
    staleTime: Number.POSITIVE_INFINITY,
    retry: false,
  })

/** The pair's hourly funding and basis facts. */
const fundingQuery = (platform: Platform, symbol: string) =>
  queryOptions({
    queryKey: marketKeys.funding(symbol),
    queryFn: ({ signal }) => fetchFunding(clientOf(platform.transport), symbol, signal),
    refetchInterval: FUNDING_REFRESH_MS,
    retry: false,
  })

/** Every tracked pair's 24-hour market; pushes keep the prices current in between while `live`. */
const tickersQuery = (platform: Platform, live: boolean) =>
  queryOptions({
    queryKey: marketKeys.tickers(),
    queryFn: ({ signal }) => fetchTickers(clientOf(platform.transport), signal),
    refetchInterval: live ? TICKERS_REFRESH_LIVE_MS : FUSED_PRICE_REFRESH_FALLBACK_MS,
    retry: false,
  })

/** The pairs the user follows; read once, and again after the user changes them. */
const watchlistQuery = (platform: Platform) =>
  queryOptions({
    queryKey: marketKeys.watchlist(),
    queryFn: ({ signal }) => fetchWatchlist(clientOf(platform.transport), signal),
    staleTime: Number.POSITIVE_INFINITY,
    retry: false,
  })

export const marketQueries = {
  fusedPrice: fusedPriceQuery,
  candles: candlesQuery,
  candleWindow: candleWindowQuery,
  funding: fundingQuery,
  tickers: tickersQuery,
  watchlist: watchlistQuery,
}
