import { endpoint } from '@/shared/lib/http'

/** Analysis endpoints read by the market chart (AnalysisAdvancedController, AnalysisController). */
export const analysisEndpoints = {
  /** The active model's latest signals for one pair and timeframe. */
  signals: endpoint('GET', '/analysis/model/signals'),
  /** Classic pivot points over the last few hours of one pair. */
  levels: endpoint('GET', '/analysis/levels/{symbol}'),
}
