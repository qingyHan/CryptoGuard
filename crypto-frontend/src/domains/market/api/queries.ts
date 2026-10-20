import { queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import { fetchCandles, fetchFusedQuote } from './market-api'
import { CANDLES_REFRESH_MS, FUSED_PRICE_REFRESH_FALLBACK_MS, FUSED_PRICE_REFRESH_LIVE_MS } from './refresh-policy'

const marketKeys = {
  all: ['market'] as const,
  fusedPrice: (symbol: string) => [...marketKeys.all, 'fused-price', symbol] as const,
  candles: (symbol: string, limit: number) => [...marketKeys.all, 'candles', symbol, '1m', limit] as const,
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

/** The last `limit` one-minute candles of `symbol`; a new candle closes every minute. */
const candlesQuery = (platform: Platform, symbol: string, limit: number) =>
  queryOptions({
    queryKey: marketKeys.candles(symbol, limit),
    queryFn: ({ signal }) => fetchCandles(clientOf(platform.transport), symbol, limit, signal),
    refetchInterval: CANDLES_REFRESH_MS,
    retry: false,
  })

export const marketQueries = { fusedPrice: fusedPriceQuery, candles: candlesQuery }
