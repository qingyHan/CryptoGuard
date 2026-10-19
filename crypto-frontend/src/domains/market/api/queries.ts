import { queryOptions } from '@tanstack/react-query'

import { clientOf } from '@/shared/lib/http'
import type { Platform } from '@/shared/lib/platform'

import { fetchFusedQuote } from './market-api'
import { FUSED_PRICE_REFRESH_FALLBACK_MS, FUSED_PRICE_REFRESH_LIVE_MS } from './refresh-policy'

const marketKeys = {
  all: ['market'] as const,
  fusedPrice: (symbol: string) => [...marketKeys.all, 'fused-price', symbol] as const,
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

export const marketQueries = { fusedPrice: fusedPriceQuery }
