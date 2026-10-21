import { endpoint } from '@/shared/lib/http'

/**
 * Analysis endpoints (AnalysisController, AnalysisAdvancedController) and the decision-quality KPIs
 * the analysis page shows (CognitionController, ADMIN and OPS only).
 */
export const analysisEndpoints = {
  /** The active model's latest signals for one pair and timeframe. */
  signals: endpoint('GET', '/analysis/model/signals'),
  /** Classic pivot points over the last few hours of one pair. */
  levels: endpoint('GET', '/analysis/levels/{symbol}'),
  /** Trend, indicators, levels, sentiment, volatility and anomalies of one pair. */
  report: endpoint('GET', '/analysis/report/{symbol}'),
  /** How the 1m, 5m, 15m and 1h timeframes agree. */
  confluence: endpoint('GET', '/analysis/timeframe/confluence'),
  /** The real-time risk decision with its pre-trade gate. */
  riskDecision: endpoint('GET', '/analysis/risk/decision'),
  /** Pearson correlation of several pairs' prices. */
  correlation: endpoint('GET', '/analysis/correlation'),
  /** Coins moving to and from exchanges on chain. */
  exchangeFlow: endpoint('GET', '/analysis/onchain/exchange-flow'),
  /** Feature drift of the model in force. */
  drift: endpoint('GET', '/analysis/model/drift'),
  /** How past signals turned out. */
  outcomes: endpoint('GET', '/analysis/model/outcomes'),
  /** The champion / challenger governance of the models. */
  governance: endpoint('GET', '/analysis/model/governance'),
  /** The models' outcome scorecards and the gate's recommendation. */
  scorecard: endpoint('GET', '/analysis/model/scorecard'),
  /** Marks a candidate artifact approved (ADMIN, OPS). */
  approveArtifact: endpoint('POST', '/analysis/model/registry/approve'),
  /** Makes an approved artifact the one in force (ADMIN, OPS). */
  promoteArtifact: endpoint('POST', '/analysis/model/registry/promote'),
  /** Puts a retired artifact back in force (ADMIN, OPS). */
  rollbackArtifact: endpoint('POST', '/analysis/model/registry/rollback'),
  /** Where a backtest run's profit came from. */
  attribution: endpoint('GET', '/analysis/attribution/{runId}'),
  /** Decision-quality KPIs. */
  decisionQuality: endpoint('GET', '/cognition/kpi'),
}
