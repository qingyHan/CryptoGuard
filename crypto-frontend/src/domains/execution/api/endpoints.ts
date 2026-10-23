import { endpoint } from '@/shared/lib/http'

/** Backtest endpoints (backend BacktestController, BacktestRunController, AnalysisAdvancedController). */
export const backtestEndpoints = {
  /** The strategies the engine runs. */
  strategies: endpoint('GET', '/backtests/strategies'),
  /** Runs a backtest to the end before answering (up to minutes); answers with the run's id. */
  createRun: endpoint('POST', '/backtests/runs'),
  /** A run's full result, with every fill and the equity curve. */
  run: endpoint('GET', '/backtests/runs/{runId}'),
  /** The account's most recent runs (`limit` 1–50), newest first. */
  recentRuns: endpoint('GET', '/analysis/backtest/runs/recent'),
}
