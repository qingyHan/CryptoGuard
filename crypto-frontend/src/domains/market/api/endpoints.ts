import { endpoint } from '@/shared/lib/http'

/**
 * Market data endpoints (backend MarketRealtimeController). Both are public: the backend serves
 * `GET /api/market/**` without sign-in (SecurityConfig), so they carry no token and the sign-in page
 * can read them too.
 */
export const marketEndpoints = {
  /** The latest fused snapshot of one symbol, with each source's price and trust. */
  fusedPrice: endpoint('GET', '/market/price', { auth: false }),
  /** Candles of fused prices for one symbol. */
  candles: endpoint('GET', '/market/kline', { auth: false }),
}
