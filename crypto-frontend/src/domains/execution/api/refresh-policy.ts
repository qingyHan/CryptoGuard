/** How often a backtest job is read while it is queued or running. */
export const JOB_POLL_MS = 2_000

/** Recent runs listed in the history. */
export const RECENT_RUNS = 20

/** How often an account the backend moves on its own (REALTIME) is read: it feeds about every minute. */
export const AUTO_ACCOUNT_REFRESH_MS = 60_000
