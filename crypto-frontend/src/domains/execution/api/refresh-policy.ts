/**
 * How long a backtest may run before the page gives up waiting: the backend runs it to the end before
 * it answers, and the proxy in front of it waits 300 seconds.
 */
export const BACKTEST_TIMEOUT_MS = 300_000

/** Recent runs listed in the history. */
export const RECENT_RUNS = 20
