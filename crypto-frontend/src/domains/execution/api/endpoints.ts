import { endpoint } from '@/shared/lib/http'

/** Backtest endpoints (backend BacktestController, BacktestRunController, AnalysisAdvancedController). */
export const backtestEndpoints = {
  /** The strategies the engine runs. */
  strategies: endpoint('GET', '/backtests/strategies'),
  /** Submits a backtest the backend runs on its own; answers at once with the queued job. */
  submitJob: endpoint('POST', '/backtests/jobs'),
  /** A job: where it has got to, and the run it made once it succeeded. */
  job: endpoint('GET', '/backtests/jobs/{jobId}'),
  /** Cancels a job: a queued one at once, a running one at its next check. */
  cancelJob: endpoint('DELETE', '/backtests/jobs/{jobId}'),
  /** A run's full result, with every fill and the equity curve. */
  run: endpoint('GET', '/backtests/runs/{runId}'),
  runTags: endpoint('GET', '/backtests/runs/{runId}/tags'),
  /** The account's most recent runs (`limit` 1–50), newest first. */
  recentRuns: endpoint('GET', '/analysis/backtest/runs/recent'),
  /** Makes (or finds) the paper account that continues a stored run; the backend reads the run itself. */
  toPaper: endpoint('POST', '/backtests/runs/{runId}/paper-trading-account'),
}

/** Paper trading endpoints (backend PaperTradingController). */
export const paperEndpoints = {
  /** The reader's accounts (not deleted), newest first; `size` 1–100. */
  list: endpoint('GET', '/paper-trading/accounts'),
  start: endpoint('POST', '/paper-trading/accounts'),
  /** Makes the account read-only: feeds are refused (409) and the backend stops moving it. */
  stop: endpoint('POST', '/paper-trading/accounts/{accountId}/stop'),
  /** Removes the account from every read; its fills are kept by the backend. */
  remove: endpoint('DELETE', '/paper-trading/accounts/{accountId}'),
  account: endpoint('GET', '/paper-trading/accounts/{accountId}'),
  /** Feeds the account the newest live bar of its interval. */
  feedRealtime: endpoint('POST', '/paper-trading/accounts/{accountId}/feed/realtime'),
  /** Feeds the account a bar written by hand. */
  feedBar: endpoint('POST', '/paper-trading/accounts/{accountId}/bars'),
}
