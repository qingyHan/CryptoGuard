/**
 * How often market data is asked for (05 §5.3). Pushes keep a quote current while the realtime link
 * is live, so the request only guards against a missed push; without the link it is the only source.
 */
export const FUSED_PRICE_REFRESH_LIVE_MS = 30_000
export const FUSED_PRICE_REFRESH_FALLBACK_MS = 5_000

/** One-minute candles: asking twice a minute keeps the forming candle at most 30 seconds behind. */
export const CANDLES_REFRESH_MS = 30_000

/** The market list while pushes keep the prices current; without them it uses the fallback above. */
export const TICKERS_REFRESH_LIVE_MS = 15_000

/** Funding facts arrive once an hour; asking every five minutes shows a new one soon after it lands. */
export const FUNDING_REFRESH_MS = 300_000

/** The funding window: the last thirty days of hourly facts. */
export const FUNDING_HOURS = 720
