/** Signals, levels and the first-screen reads change with the minute candles they come from. */
export const ANALYSIS_REFRESH_MS = 60_000

/** Correlation and on-chain flow move slowly: every three minutes. */
export const CONTEXT_REFRESH_MS = 180_000

/** Drift, outcomes, governance and the decision-quality KPIs are hourly or slower at the source. */
export const MODEL_REFRESH_MS = 300_000

/** How many recent signals are asked for. */
export const SIGNAL_LIMIT = 120

/** How many drift readings and outcome rows are asked for. */
export const DRIFT_LIMIT = 48
export const OUTCOME_LIMIT = 120

/** How many scorecard rows of each kind are asked for. */
export const SCORECARD_LIMIT = 12

/** The window of the on-chain flow, the governance view and the KPIs, in hours. */
export const FLOW_HOURS = 72
export const FLOW_WINDOWS = 24
export const GOVERNANCE_HOURS = 72
export const KPI_LOOKBACK_HOURS = 72

/** Correlation is worked out over the last day. */
export const CORRELATION_HOURS = 24
