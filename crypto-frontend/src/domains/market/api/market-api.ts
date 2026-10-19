import type { HttpClient } from '@/shared/lib/http'

import { fusedQuoteFrom, type FusedQuote } from '../model/quote'
import { fusedSnapshotOf } from './dto'
import { marketEndpoints } from './endpoints'

/** The fused price of `symbol` across all sources (no `sources` filter, so every source is shown). */
export function fetchFusedQuote(http: HttpClient, symbol: string, signal: AbortSignal): Promise<FusedQuote> {
  return http.send(marketEndpoints.fusedPrice, {
    query: { symbol, source: 'fused' },
    signal,
    parse: (data) => {
      const quote = fusedQuoteFrom(fusedSnapshotOf(data))
      if (quote === undefined) throw new TypeError('The fused snapshot has no usable price.')
      return quote
    },
  })
}
