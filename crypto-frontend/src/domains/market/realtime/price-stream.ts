import { useQueryClient } from '@tanstack/react-query'
import type { Platform } from '@/shared/lib/platform'
import { topics, useRealtimeHub, useRealtimeTopic } from '@/shared/lib/realtime'

import { marketQueries } from '../api/queries'
import { fusedQuoteFrom, isNewer, type FusedQuote } from '../model/quote'

/**
 * The quote a push on `/topic/price/{symbol}` carries (WebSocketPushService.pushPriceUpdate): the
 * collector's fused snapshot, naming the price `fusedPrice` (sometimes also `price`) and the symbol
 * `stdSymbol` (sometimes `symbol`). Anything else is not a price push.
 */
function quoteFromPush(message: unknown): FusedQuote | undefined {
  if (typeof message !== 'object' || message === null) return undefined
  const field = (name: string): unknown =>
    name in message ? Object.getOwnPropertyDescriptor(message, name)?.value : undefined
  const symbol = field('stdSymbol') ?? field('symbol')
  if (typeof symbol !== 'string') return undefined
  return fusedQuoteFrom({
    symbol,
    price: field('fusedPrice') ?? field('price'),
    timestamp: field('timestamp'),
    sourcePrices: field('sourcePrices'),
    sourceTrust: field('sourceTrust'),
    sourceRollingTrust: field('sourceRollingTrust'),
    sourceEventTimes: field('sourceEventTimes'),
  })
}

/**
 * Keeps the cached fused price of `symbol` current from realtime pushes while mounted. A push older
 * than the cached snapshot is ignored.
 */
export function useFusedPriceStream(platform: Platform, symbol: string): void {
  const client = useQueryClient()
  useRealtimeTopic(useRealtimeHub(), topics.price(symbol), (message) => {
    const quote = quoteFromPush(message)
    if (quote?.symbol !== symbol) return
    client.setQueryData<FusedQuote>(marketQueries.fusedPrice(platform, symbol, true).queryKey, (current) =>
      isNewer(quote, current) ? quote : current,
    )
  })
}
