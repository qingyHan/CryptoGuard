import { endpoint } from '@/shared/lib/http'

/** Arbitrage endpoints (backend ArbitrageController). */
export const arbitrageEndpoints = {
  /** The opportunities of a window, with the summary, the busiest routes and pairs, and source health. */
  opportunities: endpoint('GET', '/arbitrage/opportunities'),
}
