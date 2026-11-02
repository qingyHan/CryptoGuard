/**
 * How often monitoring is read (05 §5.3). None of it is pushed. The pipeline and quality state change
 * by the second, so they are read every 10 seconds; the minute trends gain a point a minute.
 */
export const MONITOR_REFRESH_MS = 10_000
export const TREND_REFRESH_MS = 30_000
