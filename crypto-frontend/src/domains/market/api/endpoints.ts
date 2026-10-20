import { endpoint } from '@/shared/lib/http'

/**
 * Market data endpoints (backend MarketRealtimeController). The market reads are public: the backend
 * serves `GET /api/market/**` without sign-in (SecurityConfig), so they carry no token and the sign-in
 * page can read them too. The watchlist belongs to the signed-in user (UserSymbolController).
 */
export const marketEndpoints = {
  /** The latest fused snapshot of one symbol, with each source's price and trust. */
  fusedPrice: endpoint('GET', '/market/price', { auth: false }),
  /** Candles of fused prices for one symbol. */
  candles: endpoint('GET', '/market/kline', { auth: false }),
  /** Candles of one pair between two moments (MarketDataController.getKlineData). */
  candleWindow: endpoint('GET', '/market/kline/{symbol}', { auth: false }),
  /** Hourly perpetual funding and basis facts of one pair (FundingRateController). */
  funding: endpoint('GET', '/market/funding-rates/{symbol}', { auth: false }),
  /** Every tracked pair's latest price and 24-hour figures. */
  tickers: endpoint('GET', '/market/list', { auth: false }),
  /** The pairs the user follows, in their order, and the pairs they may pick from. */
  watchlist: endpoint('GET', '/user/symbols'),
}
