import { endpoint } from '@/shared/lib/http'

/** Market data endpoints (backend MarketRealtimeController). */
export const marketEndpoints = {
  /** The latest fused snapshot of one symbol, with each source's price and trust. */
  fusedPrice: endpoint('GET', '/market/price'),
}
