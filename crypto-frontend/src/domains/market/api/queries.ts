import { queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import type { CandleInterval } from '../model/candle'
import { fetchCandles, fetchFusedQuote } from './market-api'
import { CANDLES_REFRESH_MS, FUSED_PRICE_REFRESH_FALLBACK_MS, FUSED_PRICE_REFRESH_LIVE_MS } from './refresh-policy'

const marketKeys = {
  all: ['market'] as const,
  fusedPrice: (symbol: string) => [...marketKeys.all, 'fused-price', symbol] as const,
  candles: (symbol: string, limit: number, interval: CandleInterval) =>
    [...marketKeys.all, 'candles', symbol, interval, limit] as const,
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

export const marketQueries = { fusedPrice: fusedPriceQuery, candles: candlesQuery }
